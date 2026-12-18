// Shared parts of the ms-appointments k6 scripts (appointments-*.js): configuration, the Keycloak admin calls that
// prepare the test data in setup(), the donation point the scripts book in, and the token handling of a virtual user.
// donors-me.js keeps its own copy of the Keycloak parts and a different client / user prefix, so the two never delete
// each other's users.
//
// Test data (all created in setup() and deleted in teardown(); what a killed run leaves is removed by
// `make load-appointments-clean`, and also by the setup() of the next run, which is why only one appointments run may
// use a realm at a time):
//   - the temporary direct-grant client `yawar-load-appts` (scopes and mappers copied from `yawar-web`);
//   - one staff user (realm role recruitment) that creates and closes the donation points;
//   - N donors, one per virtual user (the gateway limits every user to 60 requests/minute, which stays untouched).
//     Each donor is registered in ms-donors (first GET /donors/me) and then waited for until its eligibility has
//     travelled over RabbitMQ to ms-appointments, which is proven by booking and cancelling a place of a probe slot.
// Setup cost: about 0.3 s of Keycloak admin work per donor (users and tokens go 10 at a time) plus the registration and
// the eligibility wait: roughly 20 s for 20 donors and 2 to 3 minutes for 400.
import http from 'k6/http';
import { sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { randomBytes } from 'k6/crypto';

export const REALM = __ENV.REALM || 'yawar-dev';
export const KEYCLOAK_URL = (__ENV.KEYCLOAK_URL || 'http://localhost:8080').replace(/\/$/, '');
export const BASE_URL = (__ENV.BASE_URL || __ENV.GATEWAY_URL || 'http://localhost:8000').replace(/\/$/, '');
const ADMIN_USER = __ENV.KEYCLOAK_ADMIN_USER;
const ADMIN_PASSWORD = __ENV.KEYCLOAK_ADMIN_PASSWORD;
export const SHORT = /^(true|1|yes)$/i.test(__ENV.SHORT || '');

export const CLIENT_ID = 'yawar-load-appts';
export const USER_PREFIX = 'load-appt-';
const USER_DOMAIN = '@example.test';
export const THINK_TIME_S = 1.2;           // ~50 requests/minute/user, under the gateway limit of 60
const TOKEN_MARGIN_MS = 60 * 1000;
const BATCH = 10;

export const refreshFailures = new Counter('token_refresh_failures');

/** A positive integer from the environment, or the default (an empty variable counts as not set). */
export function intEnv(name, dflt) {
  const v = parseInt(__ENV[name], 10);
  return Number.isFinite(v) && v > 0 ? v : dflt;
}

/** A k6 duration such as 30s, 5m, 1h from the environment, or the default. */
export function durationEnv(name, dflt) {
  return /^\d+[smh]$/.test(__ENV[name] || '') ? __ENV[name] : dflt;
}

const KC = { tags: { api: 'keycloak' } };
const JSON_HEADERS = { 'Content-Type': 'application/json' };
export const rand = (n) => Array.from(new Uint8Array(randomBytes(n))).map((b) => (b + 256).toString(16).slice(1)).join('');

// ---------------------------------------------------------------------------------------------------------------
// Safety guard: these scripts create and delete clients and users with admin rights.
export function guard() {
  if (REALM !== 'yawar-dev' && REALM !== 'yawar-qa') {
    throw new Error(`REALM '${REALM}' is not allowed: only yawar-dev, yawar-qa`);
  }
  const m = /^https?:\/\/([^/:@?#]+)(:\d+)?(\/|$)/i.exec(KEYCLOAK_URL);
  if (!m) throw new Error(`KEYCLOAK_URL '${KEYCLOAK_URL}' is not a valid http(s) URL`);
  const host = m[1].toLowerCase();
  const local = host === 'localhost' || host === '127.0.0.1';
  if (!local && __ENV.LOAD_ALLOW_REMOTE_KEYCLOAK !== 'true') {
    throw new Error(`KEYCLOAK_URL host '${host}' is not local: set LOAD_ALLOW_REMOTE_KEYCLOAK=true to run with admin rights against it`);
  }
  if (!local && !/^https:/i.test(KEYCLOAK_URL)) {
    throw new Error(`KEYCLOAK_URL host '${host}' is not local: only https is accepted, the admin password is sent to it`);
  }
  if (!ADMIN_USER || !ADMIN_PASSWORD) {
    throw new Error('KEYCLOAK_ADMIN_USER and KEYCLOAK_ADMIN_PASSWORD are required (make exports them from deploy/local/.env)');
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Keycloak admin API
let admin = { token: null, until: 0 };
function adminToken() {
  if (admin.token && Date.now() < admin.until - 10000) return admin.token;
  const res = http.post(`${KEYCLOAK_URL}/realms/master/protocol/openid-connect/token`, {
    grant_type: 'password', client_id: 'admin-cli', username: ADMIN_USER, password: ADMIN_PASSWORD,
  }, KC);
  if (res.status !== 200) {
    throw new Error(`Keycloak admin login failed (${res.status}) at ${KEYCLOAK_URL}: check KEYCLOAK_URL and KEYCLOAK_ADMIN_*`);
  }
  admin = { token: res.json('access_token'), until: Date.now() + res.json('expires_in') * 1000 };
  return admin.token;
}
function adminParams(extra) {
  return Object.assign({ headers: Object.assign({ Authorization: `Bearer ${adminToken()}` }, JSON_HEADERS) }, KC, extra);
}
const adminUrl = (path) => `${KEYCLOAK_URL}/admin/realms/${REALM}${path}`;
const idOf = (res, what) => {
  if (res.status !== 201) throw new Error(`Creating ${what} failed: ${res.status} ${res.body}`);
  const loc = res.headers.Location || res.headers.location;
  return loc.substring(loc.lastIndexOf('/') + 1);
};

const USER_PAGE = 100;
const isLoadUser = (u) => u.email && u.email.startsWith(USER_PREFIX) && u.email.endsWith(USER_DOMAIN);

/**
 * Deletes what an earlier run left: the temporary client and every `load-appt-*@example.test` user, page by page until
 * none remain (Keycloak answers a page at a time, so a single call would leave the rest behind). It is only safe when no
 * other appointments run uses the same realm: the client id is fixed, so a parallel run would lose its client and users
 * (see the README: one appointments run at a time per realm). Returns how many were deleted.
 */
export function deleteStale() {
  const clients = http.get(adminUrl(`/clients?clientId=${CLIENT_ID}`), adminParams()).json();
  clients.forEach((c) => http.del(adminUrl(`/clients/${c.id}`), null, adminParams()));
  let deleted = 0;
  let first = 0;
  for (;;) {
    const res = http.get(adminUrl(`/users?search=${USER_PREFIX}&first=${first}&max=${USER_PAGE}`), adminParams());
    if (res.status !== 200) throw new Error(`Listing the stale users failed: ${res.status} ${res.body}`);
    const page = res.json();
    if (page.length === 0) break;
    let removed = 0;
    page.filter(isLoadUser).forEach((u) => {
      const del = http.del(adminUrl(`/users/${u.id}`), null, adminParams());
      if (del.status === 204 || del.status === 404) removed++;
    });
    deleted += removed;
    first += page.length - removed;   // the users deleted from this page no longer take a place in the next one
  }
  return { clients: clients.length, users: deleted };
}

export function createClient(secret) {
  const web = http.get(adminUrl('/clients?clientId=yawar-web'), adminParams()).json();
  if (web.length === 0) throw new Error(`Client yawar-web not found in realm ${REALM}: run make keycloak-import first`);
  const mappers = web[0].protocolMappers.map((m) => { const c = Object.assign({}, m); delete c.id; return c; });
  const client = {
    clientId: CLIENT_ID, name: 'Yawar appointments load tests (temporary)', protocol: 'openid-connect', enabled: true,
    publicClient: false, secret, standardFlowEnabled: false, implicitFlowEnabled: false,
    directAccessGrantsEnabled: true, serviceAccountsEnabled: false, fullScopeAllowed: true,
    defaultClientScopes: web[0].defaultClientScopes, optionalClientScopes: [], protocolMappers: mappers,
  };
  return idOf(http.post(adminUrl('/clients'), JSON.stringify(client), adminParams()), `client ${CLIENT_ID}`);
}

function userBody(email, password) {
  return JSON.stringify({
    username: email, email, firstName: 'Load', lastName: 'Test', enabled: true, emailVerified: true,
    attributes: { privacy_consent: ['accepted'] },
    credentials: [{ type: 'password', value: password, temporary: false }],
  });
}

/** `count` users named <USER_PREFIX><kind>-<random>, created BATCH at a time; every one is pushed to `created`. */
export function createUsers(kind, count, created) {
  for (let from = 0; from < count; from += BATCH) {
    const specs = [];
    for (let i = from; i < Math.min(from + BATCH, count); i++) {
      specs.push({ email: `${USER_PREFIX}${kind}-${rand(8)}${USER_DOMAIN}`, password: `L-${rand(12)}` });
    }
    const params = adminParams();
    const responses = http.batch(specs.map((s) => ['POST', adminUrl('/users'), userBody(s.email, s.password), params]));
    responses.forEach((r, i) => {
      specs[i].id = r.status === 201 ? idOf(r, 'user') : null;
      created.push(specs[i]);   // registered before the check below, so a half-created batch is still cleaned up
    });
    responses.forEach((r, i) => idOf(r, `user ${specs[i].email}`));
  }
}

export function assignRealmRole(userId, roleName) {
  const role = http.get(adminUrl(`/roles/${roleName}`), adminParams());
  if (role.status !== 200) throw new Error(`Realm role ${roleName} not found in ${REALM} (${role.status})`);
  const res = http.post(adminUrl(`/users/${userId}/role-mappings/realm`), JSON.stringify([role.json()]), adminParams());
  if (res.status !== 204) throw new Error(`Assigning role ${roleName} failed: ${res.status}`);
}

function session(body) {
  return { access: body.access_token, refresh: body.refresh_token, expiresAt: Date.now() + body.expires_in * 1000 };
}

function tokenRequest(secret, user) {
  return ['POST', `${KEYCLOAK_URL}/realms/${REALM}/protocol/openid-connect/token`,
    { grant_type: 'password', client_id: CLIENT_ID, client_secret: secret, username: user.email, password: user.password }, KC];
}

/** Password grant for every user, BATCH at a time; returns the sessions in the same order. */
export function loginAll(users, secret) {
  const sessions = [];
  for (let from = 0; from < users.length; from += BATCH) {
    const chunk = users.slice(from, from + BATCH);
    http.batch(chunk.map((u) => tokenRequest(secret, u))).forEach((r, i) => {
      if (r.status !== 200) throw new Error(`Token request for ${chunk[i].email} failed: ${r.status} ${r.body}`);
      sessions.push(session(r.json()));
    });
  }
  return sessions;
}

export function login(user, secret) {
  return loginAll([user], secret)[0];
}

// ---------------------------------------------------------------------------------------------------------------
// The gateway and ms-appointments
const bearer = (token, extra) => Object.assign({ Authorization: `Bearer ${token}` }, extra || {});

/**
 * The gateway answers 401 until it knows its routes and 503 until it finds the service, so readiness is proven with
 * real calls: WARMUP_SUCCESSES in a row (the earlier 503s stay in the 20-call window of the gateway's circuit breaker,
 * which would otherwise open during the test).
 */
const WARMUP_SUCCESSES = 25;
const WARMUP_TIMEOUT_S = 150;
export function awaitGateway(token) {
  const deadline = Date.now() + WARMUP_TIMEOUT_S * 1000;
  let last = -1;
  let successes = 0;
  while (Date.now() < deadline) {
    const res = http.get(`${BASE_URL}/api/v1/donation-points?size=1`, { headers: bearer(token), tags: { api: 'warmup' } });
    last = res.status;
    successes = last === 200 ? successes + 1 : 0;
    if (successes === WARMUP_SUCCESSES) return;
    sleep(last === 200 ? 0.2 : 2);
  }
  throw new Error(`GET ${BASE_URL}/api/v1/donation-points did not answer 200 ${WARMUP_SUCCESSES} times in a row in ${WARMUP_TIMEOUT_S} s (last status ${last}): is ms-appointments registered in Eureka?`);
}

/** All 7 days of the week with the same window, so slots exist whatever the day the test runs. */
export function everyDay(opens, closes, slotMinutes, capacity) {
  return ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY']
    .map((dayOfWeek) => ({ dayOfWeek, opens, closes, slotMinutes, capacity }));
}

/** Creates a FIXED point; returns its id. */
export function createPoint(staffToken, schedules) {
  const body = {
    type: 'FIXED', name: `load-point-${rand(4)}`, address: 'Load Test Street', lat: -0.2102, lon: -78.5043, schedules,
  };
  const res = http.post(`${BASE_URL}/api/v1/donation-points`, JSON.stringify(body),
    { headers: bearer(staffToken, JSON_HEADERS), tags: { api: 'setup' } });
  if (res.status !== 201) throw new Error(`Creating the donation point failed: ${res.status} ${res.body}`);
  return res.json('id');
}

/** The slots with free places the point lists (next 7 days), by start: [{ id, startsAt (ms), capacity, free }]. */
export function freeSlots(token, pointId) {
  const res = http.get(`${BASE_URL}/api/v1/donation-points/${pointId}`, { headers: bearer(token), tags: { api: 'setup' } });
  if (res.status !== 200) throw new Error(`Reading the donation point failed: ${res.status} ${res.body}`);
  return res.json('freeSlots')
    .map((s) => ({ id: s.id, startsAt: Date.parse(s.startsAt), capacity: s.capacity, free: s.free }))
    .sort((a, b) => a.startsAt - b.startsAt);
}

/** Closes a point (PUT with its own data and status CLOSED); returns null, or a short reason when it failed. */
export function closePoint(staffToken, pointId) {
  const got = http.get(`${BASE_URL}/api/v1/donation-points/${pointId}`, { headers: bearer(staffToken), tags: { api: 'setup' } });
  if (got.status !== 200) return `read ${got.status}`;
  const p = got.json();
  const body = { name: p.name, address: p.address, lat: p.lat, lon: p.lon, schedules: p.schedules,
    validFrom: p.validFrom, validTo: p.validTo, status: 'CLOSED' };
  const res = http.put(`${BASE_URL}/api/v1/donation-points/${pointId}`, JSON.stringify(body),
    { headers: bearer(staffToken, Object.assign({ 'If-Match': got.headers.Etag || got.headers.ETag }, JSON_HEADERS)), tags: { api: 'setup' } });
  return res.status === 200 ? null : `close ${res.status}`;
}

/**
 * Registers every donor in ms-donors (GET /donors/me) and waits until ms-appointments knows each of them: a booking
 * of `probeSlotId` answers 409 donor-not-ready until their eligibility arrived; a 201 is cancelled at once.
 */
export function makeBookable(sessions, probeSlotId, timeoutS) {
  const deadline = Date.now() + (timeoutS || 300) * 1000;
  let pending = sessions.map((s, i) => i);
  // Registration: the first call of a donor creates its profile.
  while (pending.length > 0) {
    const next = [];
    for (let from = 0; from < pending.length; from += BATCH) {
      const chunk = pending.slice(from, from + BATCH);
      http.batch(chunk.map((i) => ['GET', `${BASE_URL}/api/v1/donors/me`, null, { headers: bearer(sessions[i].access), tags: { api: 'setup' } }]))
        .forEach((r, k) => { if (r.status !== 200) next.push(chunk[k]); });
    }
    pending = next;
    if (pending.length > 0) {
      if (Date.now() > deadline) throw new Error(`${pending.length} donors could not be registered in ms-donors in time`);
      sleep(2);
    }
  }
  // Eligibility: one booking attempt per pending donor and round.
  pending = sessions.map((s, i) => i);
  while (pending.length > 0) {
    const next = [];
    for (let from = 0; from < pending.length; from += BATCH) {
      const chunk = pending.slice(from, from + BATCH);
      const responses = http.batch(chunk.map((i) => ['POST', `${BASE_URL}/api/v1/appointments`,
        JSON.stringify({ slotId: probeSlotId }),
        { headers: bearer(sessions[i].access, Object.assign({ 'Idempotency-Key': `probe-${rand(12)}` }, JSON_HEADERS)),
          tags: { api: 'setup' }, responseCallback: http.expectedStatuses(201, 409) }]));
      const cancels = [];
      responses.forEach((r, k) => {
        if (r.status === 201) {
          cancels.push(['DELETE', `${BASE_URL}/api/v1/appointments/${r.json('id')}`, null, { headers: bearer(sessions[chunk[k]].access), tags: { api: 'setup' } }]);
        } else if (r.status === 409) {
          next.push(chunk[k]);
        } else {
          throw new Error(`Probe booking answered ${r.status} ${r.body}`);
        }
      });
      if (cancels.length > 0) {
        http.batch(cancels).forEach((r) => {
          if (r.status !== 204) throw new Error(`Cancelling a probe booking answered ${r.status} ${r.body}`);
        });
      }
    }
    pending = next;
    if (pending.length > 0) {
      if (Date.now() > deadline) throw new Error(`${pending.length} donors did not become bookable in time (is RabbitMQ up and ms-appointments consuming?)`);
      sleep(2);
    }
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Whole setup / teardown shared by the scripts
/**
 * Creates the client, the staff user, `donorCount` bookable donors and the points. `points(staffToken)` receives the
 * staff token and returns whatever the script needs about its points as { probeSlotId, ..., pointIds: [...] }.
 * Returns the data given to the virtual users (it holds tokens: handleSummary removes it from the reports).
 */
export function prepare(donorCount, points) {
  guard();
  const ctx = { clientUuid: null, userIds: [], pointIds: [] };
  const created = [];
  const secret = rand(16);
  let staff = null;
  try {
    deleteStale();
    ctx.clientUuid = createClient(secret);
    createUsers('staff', 1, created);
    createUsers('donor', donorCount, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    staff = created[0];
    const donors = created.slice(1);
    assignRealmRole(staff.id, 'recruitment');
    const staffSession = login(staff, secret);
    awaitGateway(staffSession.access);
    const planned = points(staffSession.access);
    ctx.pointIds = planned.pointIds;
    const sessions = loginAll(donors, secret);
    makeBookable(sessions, planned.probeSlotId);
    return Object.assign({}, planned, { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, staff, sessions, startedAt: Date.now() });
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    cleanup(Object.assign(ctx, { secret, staff }));   // teardown() does not run when setup() fails
    throw e;
  }
}

/** Closes the points, then deletes the client and the users. Returns how many things could not be removed. */
export function cleanup(ctx) {
  const failures = [];
  const attempt = (label, fn) => {
    try {
      const res = fn();
      if (res && res.status !== undefined && res.status !== 204 && res.status !== 404) failures.push(`${label}: ${res.status}`);
      if (typeof res === 'string') failures.push(`${label}: ${res}`);
    } catch (e) {
      failures.push(`${label}: ${e.message}`);
    }
  };
  if (ctx.staff && ctx.pointIds && ctx.pointIds.length > 0) {
    try {
      const staffToken = login(ctx.staff, ctx.secret).access;
      ctx.pointIds.forEach((id) => attempt(`close point ${id}`, () => closePoint(staffToken, id)));
    } catch (e) {
      failures.push(`staff login for closing the points: ${e.message}`);
    }
  }
  // The client first: it is what must never stay behind.
  if (ctx.clientUuid) attempt('client', () => http.del(adminUrl(`/clients/${ctx.clientUuid}`), null, adminParams()));
  (ctx.userIds || []).forEach((id) => attempt(`user ${id}`, () => http.del(adminUrl(`/users/${id}`), null, adminParams())));
  if (failures.length > 0) {
    console.error(`LOAD CLEANUP FAILED, delete client ${CLIENT_ID}, ${USER_PREFIX}* users and the load-point-* points of realm ${REALM} by hand: ${failures.slice(0, 10).join('; ')}`);
  }
  return failures.length;
}

export function finish(data) {
  const left = cleanup(data);
  if (left > 0) throw new Error(`${left} temporary objects could not be removed (see above)`);
}

// ---------------------------------------------------------------------------------------------------------------
// Virtual user: its donor, its token (refreshed a minute before it expires)
let current = null;

/** The access token of this VU's donor, or null when it could not be refreshed (counted, and the VU skips the turn). */
export function vuToken(data) {
  if (current === null) {
    current = data.sessions[(__VU - 1) % data.sessions.length];
  }
  if (Date.now() < current.expiresAt - TOKEN_MARGIN_MS) return current.access;
  const res = http.post(`${KEYCLOAK_URL}/realms/${REALM}/protocol/openid-connect/token`, {
    grant_type: 'refresh_token', client_id: CLIENT_ID, client_secret: data.secret, refresh_token: current.refresh,
  }, KC);
  if (res.status !== 200) {
    refreshFailures.add(1);
    return null;
  }
  current = session(res.json());
  return current.access;
}

export function authHeaders(token, extra) {
  return bearer(token, extra);
}

export const JSON_TYPE = JSON_HEADERS;
