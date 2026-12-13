// The traffic of the load, stress and spike scripts: what one donor does in one iteration, and the setup that gives
// them a point with many places.
//
//   35 %  list the donation points               GET    /api/v1/donation-points?size=20
//   30 %  list the slots of one point            GET    /api/v1/donation-points/{id}
//   35 %  book a slot and give the place back     POST   /api/v1/appointments   then   DELETE /api/v1/appointments/{id}
//
// Every request is followed by the think time of 1.2 s, so one donor stays under the gateway limit of 60 requests a
// minute. The slots have capacity 500, so a booking is expected to answer 201 (a 409 is a failure here); the
// contention on the last place is the job of appointments-last-place.js.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import * as y from './yawar.js';

export const rateLimited = new Counter('appointments_rate_limited');
export const bookings = new Counter('appointments_booked');

const MIN_AHEAD_MS = 2 * 60 * 60 * 1000;   // a slot that starts within two hours may start during the run

/** setup() of the mixed scripts: one point open every day 08:00-17:00 (18 slots a day), 500 places per slot. */
export function prepareMix(donors) {
  return y.prepare(donors, (staffToken) => {
    const pointId = y.createPoint(staffToken, y.everyDay('08:00', '17:00', 30, 500));
    const now = Date.now();
    const usable = y.freeSlots(staffToken, pointId).filter((s) => s.startsAt > now + MIN_AHEAD_MS);
    if (usable.length < 10) {
      throw new Error(`The point offers only ${usable.length} slots more than two hours ahead`);
    }
    const bookSlots = usable.map((s) => s.id).slice(0, 100);
    return { pointId, bookSlots, probeSlotId: bookSlots[bookSlots.length - 1], pointIds: [pointId] };
  });
}

function params(token, api, tag, expected, extra) {
  const tags = Object.assign({ gw: 'yes', api }, tag);
  const p = { headers: y.authHeaders(token, extra), tags };
  if (expected) p.responseCallback = http.expectedStatuses(...expected);
  return p;
}

function note(res) {
  if (res.status === 429) rateLimited.add(1);
}

/** One iteration of a donor. `tag` adds tags to every request (the stress script puts its stage there). */
export function iteration(data, tag) {
  const token = y.vuToken(data);
  if (token === null) {
    sleep(y.THINK_TIME_S);
    return;
  }
  const r = Math.random();
  if (r < 0.35) {
    const res = http.get(`${y.BASE_URL}/api/v1/donation-points?size=20`, params(token, 'list_points', tag));
    note(res);
    check(res, { 'list points: 200': (x) => x.status === 200 });
    sleep(y.THINK_TIME_S);
  } else if (r < 0.65) {
    const res = http.get(`${y.BASE_URL}/api/v1/donation-points/${data.pointId}`, params(token, 'list_slots', tag));
    note(res);
    check(res, { 'list slots: 200': (x) => x.status === 200 });
    sleep(y.THINK_TIME_S);
  } else {
    const slot = data.bookSlots[Math.floor(Math.random() * data.bookSlots.length)];
    const key = `k6-${__VU}-${__ITER}-${Date.now()}`;
    const booked = http.post(`${y.BASE_URL}/api/v1/appointments`, JSON.stringify({ slotId: slot }),
      params(token, 'book', tag, [201], Object.assign({ 'Idempotency-Key': key }, y.JSON_TYPE)));
    note(booked);
    const ok = check(booked, { 'book: 201': (x) => x.status === 201 });
    sleep(y.THINK_TIME_S);
    if (ok) {
      bookings.add(1);
      const cancelled = http.del(`${y.BASE_URL}/api/v1/appointments/${booked.json('id')}`, null,
        params(token, 'cancel', tag, [204]));
      note(cancelled);
      check(cancelled, { 'cancel: 204': (x) => x.status === 204 });
      sleep(y.THINK_TIME_S);
    }
  }
}
