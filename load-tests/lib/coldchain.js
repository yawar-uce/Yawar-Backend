// Shared parts of the ms-cold-chain k6 scripts (coldchain-*.js): configuration, the Keycloak admin calls that prepare the
// test data in setup(), the fleet of fridges the scripts read, the metrics that tell load shedding from errors, and the
// token handling of a virtual user. Same conventions as lib/yawar.js (appointments), with its own client and user prefix
// so that the two families never delete each other's users:
//   - the temporary direct-grant client `yawar-load-cc` (scopes and mappers copied from `yawar-web`);
//   - N logistics users (realm role `logistics`), one per virtual user: the gateway limits every user to 60 requests a
//     minute, which stays untouched (think time 1.2 s, about 50 requests a minute per user).
//
// The fleet: FLEET_SIZE fridges with fixed labels `load-cc-fridge-001..` in one fixed location, registered with a fixed
// Idempotency-Key per label. A repeat of that registration returns the stored fridge (201, same id), so every run, in any
// database, finds the same fleet and the database does not grow with every run: fridges cannot be deleted through the API.
//
// Load shedding is not an error. The gateway has a bulkhead per route; a call that does not fit gets 503 problem+json
// (type about:blank) with Retry-After 1 to 5. It is counted in `coldchain_shed` and kept out of `coldchain_errors`, which
// is what the thresholds gate on. Any other non-200 (401, 403, 429, 500, a breaker 503 with Retry-After 30, a service 503)
// is an error. http_req_failed is NOT used: it would count the shed answers as failures. The p95 of the duration is read
// from `expected_response:true`, i.e. answers with status 200 only, so quick 503s cannot flatter it.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import { randomBytes } from 'k6/crypto';

export const REALM = __ENV.REALM || 'yawar-dev';
export const KEYCLOAK_URL = (__ENV.KEYCLOAK_URL || 'http://localhost:8080').replace(/\/$/, '');
export const BASE_URL = (__ENV.BASE_URL || __ENV.GATEWAY_URL || 'http://localhost:8000').replace(/\/$/, '');
const ADMIN_USER = __ENV.KEYCLOAK_ADMIN_USER;
const ADMIN_PASSWORD = __ENV.KEYCLOAK_ADMIN_PASSWORD;
export const SHORT = /^(true|1|yes)$/i.test(__ENV.SHORT || '');

export const CLIENT_ID = 'yawar-load-cc';
export const USER_PREFIX = 'load-cc-';
const USER_DOMAIN = '@example.test';
export const FLEET_PREFIX = 'load-cc-fridge-';
const FLEET_LOCATION = '00000000-0000-4000-8000-00000000c0c0';   // fixed: foreign id of a location that does not exist
export const THINK_TIME_S = 1.2;           // ~50 requests/minute/user, under the gateway limit of 60
const TOKEN_MARGIN_MS = 60 * 1000;
const BATCH = 10;

export const refreshFailures = new Counter('token_refresh_failures');
export const errors = new Rate('coldchain_errors');   // answered with anything but 200 or a bulkhead 503
export const shed = new Rate('coldchain_shed');       // answered with the 503 of the gateway's bulkhead
export const otherUnavailable = new Counter('coldchain_other_503');   // 503 that is not the bulkhead (breaker, fallback, service)
export const rateLimited = new Counter('coldchain_rate_limited');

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
export const JSON_TYPE = JSON_HEADERS;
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
// Keycloak admin API (the admin token lives about a minute: renewed on demand)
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
 * Deletes what an earlier run left: the temporary client and every `load-cc-*@example.test` user, page by page until none
 * remain. Only safe when no other cold-chain load run uses the realm (fixed client id and prefix on purpose: a killed
 * run's leftovers must be findable). Returns how many were deleted.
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

/**
 * The temporary client. `claims` (name: value) are written into every token of the client in place of the mapper of that
 * claim: for what a user of the realm gets from the Active Directory, e.g. `site`.
 */
export function createClient(secret, claims = {}) {
  const web = http.get(adminUrl('/clients?clientId=yawar-web'), adminParams()).json();
  if (web.length === 0) throw new Error(`Client yawar-web not found in realm ${REALM}: run make keycloak-import first`);
  const mappers = web[0].protocolMappers
    .filter((m) => !((m.config || {})['claim.name'] in claims))
    .map((m) => { const c = Object.assign({}, m); delete c.id; return c; })
    .concat(Object.keys(claims).map((name) => ({
      name: `load ${name}`, protocol: 'openid-connect', protocolMapper: 'oidc-hardcoded-claim-mapper',
      config: { 'claim.name': name, 'claim.value': claims[name], 'jsonType.label': 'String', 'access.token.claim': 'true' },
    })));
  const client = {
    clientId: CLIENT_ID, name: 'Yawar cold-chain load tests (temporary)', protocol: 'openid-connect', enabled: true,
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

export function createLogisticsUsers(count, created) {
  createUsers('logistics', count, created);
}

/** `count` users of one realm role, `<USER_PREFIX>user-<random>`, created and given the role BATCH at a time; each is pushed to `created`. */
export function createUsers(roleName, count, created) {
  const role = http.get(adminUrl(`/roles/${roleName}`), adminParams());
  if (role.status !== 200) throw new Error(`Realm role ${roleName} not found in ${REALM} (${role.status}): run make keycloak-import`);
  const roleBody = JSON.stringify([role.json()]);
  for (let from = 0; from < count; from += BATCH) {
    const specs = [];
    for (let i = from; i < Math.min(from + BATCH, count); i++) {
      specs.push({ email: `${USER_PREFIX}user-${rand(8)}${USER_DOMAIN}`, password: `L-${rand(12)}` });
    }
    const params = adminParams();
    const responses = http.batch(specs.map((s) => ['POST', adminUrl('/users'), userBody(s.email, s.password), params]));
    responses.forEach((r, i) => {
      specs[i].id = r.status === 201 ? idOf(r, 'user') : null;
      created.push(specs[i]);   // registered before the check below, so a half-created batch is still cleaned up
    });
    responses.forEach((r, i) => idOf(r, `user ${specs[i].email}`));
    http.batch(specs.map((s) => ['POST', adminUrl(`/users/${s.id}/role-mappings/realm`), roleBody, params]))
      .forEach((r) => { if (r.status !== 204) throw new Error(`Assigning role ${roleName} failed: ${r.status}`); });
  }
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

// ---------------------------------------------------------------------------------------------------------------
// The gateway and ms-cold-chain
export const bearer = (token, extra) => Object.assign({ Authorization: `Bearer ${token}` }, extra || {});

/**
 * The gateway answers 401 until it knows its routes and 503 until it finds the service, so readiness is proven with real
 * calls: WARMUP_SUCCESSES in a row (the earlier 503s stay in the 20-call window of the gateway's circuit breaker, which
 * would otherwise open during the test).
 */
const WARMUP_SUCCESSES = 25;
const WARMUP_TIMEOUT_S = 150;
export function awaitGateway(token) {
  const deadline = Date.now() + WARMUP_TIMEOUT_S * 1000;
  let last = -1;
  let successes = 0;
  while (Date.now() < deadline) {
    const res = http.get(`${BASE_URL}/api/v1/fridges?size=1`, { headers: bearer(token), tags: { api: 'warmup' } });
    last = res.status;
    successes = last === 200 ? successes + 1 : 0;
    if (successes === WARMUP_SUCCESSES) return;
    sleep(last === 200 ? 0.2 : 2);
  }
  throw new Error(`GET ${BASE_URL}/api/v1/fridges did not answer 200 ${WARMUP_SUCCESSES} times in a row in ${WARMUP_TIMEOUT_S} s (last status ${last}): is ms-cold-chain registered in Eureka?`);
}

export const fleetLabel = (i) => `${FLEET_PREFIX}${String(i + 1).padStart(3, '0')}`;

/** The id of the fridge with this label, found by listing (only needed when a label exists under another key). */
function findByLabel(token, label) {
  for (let page = 0; page < 200; page++) {
    const res = http.get(`${BASE_URL}/api/v1/fridges?page=${page}&size=50`, { headers: bearer(token), tags: { api: 'setup' } });
    if (res.status !== 200) throw new Error(`Listing the fridges failed: ${res.status} ${res.body}`);
    const found = res.json('items').find((f) => f.label === label && f.locationId === FLEET_LOCATION);
    if (found) return found.id;
    if ((page + 1) * 50 >= res.json('total')) break;
  }
  throw new Error(`Fridge ${label} exists but could not be found in the listing`);
}

/**
 * Registers (or finds) the fleet and returns [{ id, label }]. Registration is idempotent by key, so a second run gets the
 * same fridges. The calls are spread over the sessions (the per-user limit is 60 a minute, burst 60).
 */
export function ensureFleet(sessions, size) {
  const fleet = [];
  for (let i = 0; i < size; i++) {
    const label = fleetLabel(i);
    const token = sessions[i % sessions.length].access;
    const res = http.post(`${BASE_URL}/api/v1/fridges`,
      JSON.stringify({ component: 'RED_CELLS', label, locationId: FLEET_LOCATION }),
      { headers: bearer(token, Object.assign({ 'Idempotency-Key': `load-cc-fleet-${i + 1}` }, JSON_HEADERS)), tags: { api: 'setup' } });
    if (res.status === 201) {
      fleet.push({ id: res.json('id'), label });
    } else if (res.status === 409 || res.status === 422) {
      // The label exists (registered with another key) or the key was used for another fridge: look it up.
      fleet.push({ id: findByLabel(token, label), label });
    } else {
      throw new Error(`Registering fridge ${label} failed: ${res.status} ${res.body}`);
    }
  }
  return fleet;
}

/**
 * Creates the client and `users` logistics users, waits for the route, registers the fleet and returns what the virtual
 * users need (it holds tokens: handleSummary removes it from the reports).
 */
export function prepare(users, fleetSize) {
  guard();
  const ctx = { clientUuid: null, userIds: [] };
  const created = [];
  const secret = rand(16);
  try {
    deleteStale();
    ctx.clientUuid = createClient(secret);
    createLogisticsUsers(users, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    const sessions = loginAll(created, secret);
    awaitGateway(sessions[0].access);
    const fleet = ensureFleet(sessions, fleetSize);
    return { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, sessions, fleet, startedAt: Date.now() };
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    cleanup(ctx);   // teardown() does not run when setup() fails
    throw e;
  }
}

/** Deletes the client and the users. Returns how many things could not be removed. */
export function cleanup(ctx) {
  const failures = [];
  const attempt = (label, fn) => {
    try {
      const res = fn();
      if (res && res.status !== undefined && res.status !== 204 && res.status !== 404) failures.push(`${label}: ${res.status}`);
    } catch (e) {
      failures.push(`${label}: ${e.message}`);
    }
  };
  // The client first: it is what must never stay behind.
  if (ctx.clientUuid) attempt('client', () => http.del(adminUrl(`/clients/${ctx.clientUuid}`), null, adminParams()));
  (ctx.userIds || []).forEach((id) => attempt(`user ${id}`, () => http.del(adminUrl(`/users/${id}`), null, adminParams())));
  if (failures.length > 0) {
    console.error(`LOAD CLEANUP FAILED, delete client ${CLIENT_ID} and the ${USER_PREFIX}* users of realm ${REALM} by hand (make load-coldchain-clean): ${failures.slice(0, 10).join('; ')}`);
  }
  return failures.length;
}

export function finish(data) {
  const left = cleanup(data);
  if (left > 0) throw new Error(`${left} temporary objects could not be removed (see above)`);
}

// ---------------------------------------------------------------------------------------------------------------
// Virtual user: its token (refreshed a minute before it expires)
let current = null;

/** The access token of this VU's user, or null when it could not be refreshed (counted, and the VU skips the turn). */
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

// ---------------------------------------------------------------------------------------------------------------
// Answers: 200, shed, or error
/** The gateway's answer when the bulkhead of the route is full: 503 problem+json (type about:blank), Retry-After 1 to 5. */
export function isBulkheadRejection(res) {
  if (res.status !== 503) return false;
  const retry = parseInt(res.headers['Retry-After'], 10);
  return Number.isFinite(retry) && retry >= 1 && retry <= 5 && /"type":"about:blank"/.test(res.body || '');
}

/** Records one answer: 200 is fine, the bulkhead's 503 is shed, everything else is an error. Returns true for 200. */
export function record(res, tag) {
  const isShed = isBulkheadRejection(res);
  const ok = res.status === 200;
  shed.add(isShed, tag);
  errors.add(!ok && !isShed, tag);
  if (res.status === 429) rateLimited.add(1);
  if (res.status === 503 && !isShed) otherUnavailable.add(1);
  return ok;
}

function get(token, path, api, tag, name) {
  const res = http.get(`${BASE_URL}${path}`, {
    headers: bearer(token), tags: Object.assign({ gw: 'yes', api, name: `${BASE_URL}${name}` }, tag),
  });
  const ok = record(res, tag);
  check(res, { [`${api}: 200 or shed`]: (x) => x.status === 200 || isBulkheadRejection(x) });
  sleep(THINK_TIME_S);
  return ok ? res : null;
}

/**
 * One iteration of a logistics user watching the dashboard (every request is followed by the think time):
 *   25 % the fridges, one page of 20      GET /api/v1/fridges?size=20 (a fifth of them only EXCURSION)
 *   15 % the summary                      GET /api/v1/fridges/summary
 *   25 % one fridge                       GET /api/v1/fridges/{id}
 *   25 % its readings, last hour          GET /api/v1/fridges/{id}/readings?from&to&size=50
 *   10 % its excursions                   GET /api/v1/fridges/{id}/excursions
 * `tag` adds tags to every request (the stress script puts its stage there, the spike its phase).
 */
export function iteration(data, tag) {
  const token = vuToken(data);
  if (token === null) {
    sleep(THINK_TIME_S);
    return;
  }
  const fridge = data.fleet[Math.floor(Math.random() * data.fleet.length)];
  const r = Math.random();
  if (r < 0.25) {
    const status = Math.random() < 0.2 ? '&status=EXCURSION' : '';
    get(token, `/api/v1/fridges?size=20${status}`, 'list', tag, '/api/v1/fridges');
  } else if (r < 0.40) {
    get(token, '/api/v1/fridges/summary', 'summary', tag, '/api/v1/fridges/summary');
  } else if (r < 0.65) {
    get(token, `/api/v1/fridges/${fridge.id}`, 'detail', tag, '/api/v1/fridges/{id}');
  } else if (r < 0.90) {
    const to = new Date();
    const from = new Date(to.getTime() - 60 * 60 * 1000);
    get(token, `/api/v1/fridges/${fridge.id}/readings?from=${from.toISOString()}&to=${to.toISOString()}&size=50`,
      'readings', tag, '/api/v1/fridges/{id}/readings');
  } else {
    get(token, `/api/v1/fridges/${fridge.id}/excursions?size=20`, 'excursions', tag, '/api/v1/fridges/{id}/excursions');
  }
}
