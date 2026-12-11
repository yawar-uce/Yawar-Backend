// Cleans what a killed or failed cold-chain load run left behind (`make load-coldchain-clean`): the temporary client
// `yawar-load-cc` and every `load-cc-*@example.test` user, page by page until none remain. It sends no load.
// What it does NOT remove: the fleet fridges `load-cc-fridge-*` and their readings in coldchain_db, because fridges cannot be
// deleted through the API (they are few, fixed and reused by every run; `make reset` removes them locally). The make target
// also stops a simulator container a killed run left running (see load-tests/coldchain.sh).
//
// Only run it when no other cold-chain load run uses the realm (they share the client id and the user prefix).
import * as c from './lib/coldchain.js';

export const options = { vus: 1, iterations: 1 };

export default function () {
  c.guard();
  const stale = c.deleteStale();
  console.log(`Removed ${stale.clients} client(s) and ${stale.users} user(s) left by earlier cold-chain runs`);
}
