// Cleans what a killed or failed appointments load run left behind (`make load-appointments-clean`):
//   1. the temporary client `yawar-load-appts` and every `load-appt-*@example.test` user, page by page until none remain;
//   2. every ACTIVE donation point named `load-point-*`, closed through a staff user this script creates (role
//      recruitment) and removes again, together with its own temporary client.
// It sends no load: one iteration, a few hundred requests at most. Closed points disappear from the listings and their
// BOOKED appointments become POINT_CLOSED; the rows stay in appointments_db (`make reset` removes them). It does not
// touch anything else: only the prefixes `load-appt-` and `load-point-`.
//
// Only run it when no other appointments run uses the realm (they share the client id and the user prefix).
import http from 'k6/http';
import * as y from './lib/yawar.js';

export const options = { vus: 1, iterations: 1 };

const POINT_PREFIX = 'load-point-';
const PAGE_SIZE = 50;
const MAX_PAGES = 200;

/** Every listed (ACTIVE) point whose name starts with load-point-, all pages. */
function loadPoints(staffToken) {
  const found = [];
  for (let page = 0; page < MAX_PAGES; page++) {
    const res = http.get(`${y.BASE_URL}/api/v1/donation-points?page=${page}&size=${PAGE_SIZE}`,
      { headers: y.authHeaders(staffToken), tags: { api: 'cleanup' } });
    if (res.status !== 200) throw new Error(`Listing the donation points failed: ${res.status} ${res.body}`);
    res.json('items').filter((p) => (p.name || '').startsWith(POINT_PREFIX)).forEach((p) => found.push(p.id));
    if (!res.json('hasNext')) return found;
  }
  throw new Error(`More than ${MAX_PAGES} pages of donation points: clean them by hand`);
}

export default function () {
  y.guard();
  const stale = y.deleteStale();
  console.log(`Removed ${stale.clients} client(s) and ${stale.users} user(s) left by earlier runs`);

  const secret = y.rand(16);
  const ctx = { clientUuid: null, userIds: [], pointIds: [], staff: null, secret };
  const created = [];
  let closed = 0;
  const failures = [];
  try {
    ctx.clientUuid = y.createClient(secret);
    y.createUsers('staff', 1, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    ctx.staff = created[0];
    y.assignRealmRole(ctx.staff.id, 'recruitment');
    const token = y.login(ctx.staff, secret).access;
    y.awaitGateway(token);
    const points = loadPoints(token);
    points.forEach((id) => {
      const problem = y.closePoint(token, id);
      if (problem) failures.push(`point ${id}: ${problem}`);
      else closed++;
    });
    console.log(`Closed ${closed} of ${points.length} active ${POINT_PREFIX}* point(s)`);
  } finally {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    ctx.pointIds = [];     // already closed above; cleanup() would only repeat it
    const left = y.cleanup(ctx);
    if (left > 0) failures.push(`${left} temporary object(s) could not be removed`);
  }
  if (failures.length > 0) {
    throw new Error(`Clean-up incomplete: ${failures.slice(0, 10).join('; ')}`);
  }
}
