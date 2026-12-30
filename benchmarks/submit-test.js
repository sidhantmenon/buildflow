import http from "k6/http";
import { check } from "k6";
import { Trend } from "k6/metrics";
import { textSummary } from "https://jslib.k6.io/k6-summary/0.1.0/index.js";

const BASE = __ENV.BASE_URL || "http://api:8080";
const RUN = __ENV.RUN || "test";
const LABEL = __ENV.LABEL || "before"; // results folder: before / after

const submitDuration = new Trend("submit_duration", true);

export const options = {
  scenarios: {
    submit: {
      executor: "constant-arrival-rate",
      rate: 20,
      timeUnit: "1s",
      duration: "30s",
      preAllocatedVUs: 20,
      maxVUs: 50,
    },
  },
  summaryTrendStats: ["avg", "med", "p(95)", "p(99)", "max"],
};

export function setup() {
  const user = { username: `nech${Date.now()}`, password: "benchpass" };
  const params = { headers: { "Content-Type": "application/json" } };

  http.post(`${BASE}/auth/register`, JSON.stringify(user), params);
  const res = http.post(`${BASE}/auth/login`, JSON.stringify(user), params);
  if (res.status !== 200) {
    throw new Error(`Login failed: ${res.status} ${res.body}`);
  }
  return { token: res.json("token") };
}

export default function (data) {
  const body = JSON.stringify({
    repoUrl: "https://github.com/x/y",
    branch: "main",
    command: "echo bench",
  });
  const res = http.post(`${BASE}/api/jobs`, body, {
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${data.token}`,
    },
  });
  submitDuration.add(res.timings.duration);
  check(res, { "created (201)": (r) => r.status === 201 });
}

export function handleSummary(data) {
  return {
    stdout: textSummary(data, { indent: " ", enableColors: false }),
    [`/scripts/results/${LABEL}/submit-${RUN}.json`]: JSON.stringify(
      data,
      null,
      2,
    ),
  };
}
