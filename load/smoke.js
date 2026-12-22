// k6 smoke test: proves the load setup works before a real "break it" script exists.
// Mac:   docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < load/smoke.js
// Linux / Raspberry Pi: docker run --rm -i --network host grafana/k6 run - < load/smoke.js
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';

export const options = { vus: 20, duration: '10s' };

export default function () {
  const res = http.get(`${BASE}/actuator/health`);
  check(res, { 'status 200': (r) => r.status === 200 });
}
