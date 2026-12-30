# Benchmarks

Scripts that measure BuildFlow's speed and reliability. Each fix on the roadmap
is measured with the same scripts before and after, so every number can be rerun.

## Machine

|        |                                                                                            |
| ------ | ------------------------------------------------------------------------------------------ |
| CPU    | Intel Core i5-1335U (10 cores: 2 performance + 8 efficiency, 12 threads), 15 W laptop chip |
| RAM    | 8 GB                                                                                       |
| OS     | Windows 11 Home Single Language                                                            |
| Docker | Docker Engine 29.9.3 (VM limited to 12 CPUs, 3.7 GB RAM)                                   |
| k6     | v2.4.0                                                                                     |
| Setup  | Full stack in Docker Compose, 3 workers, everything on this one laptop                     |

Note: Docker's 3.7 GB RAM is shared by 5 JVMs plus Postgres, RabbitMQ and Redis, so memory is tight. This is the likely cause of slow worker startups (10–40 s) and may explain the delayed start in round 43.

## Code measured ("before")

Service code at commit `8d8f954` (Day 13: `started_at` / `finished_at` added).
Later commits up to `3b252be` changed only the benchmark scripts.

## Results — before (29 Dec 2026)

| Test                            | Result                                             |
| ------------------------------- | -------------------------------------------------- |
| Submit response time, p95       | **26.2 ms** (median of 3 runs: 32.2, 26.2, 24.6)   |
| Jobs lost in a RabbitMQ restart | **564 of 1,000** (median of 3 runs: 623, 545, 564) |
| Jobs lost after a worker kill   | **0 of 49**                                        |
| Recovery after a worker kill    | median **31 s**, p95 56.8 s, worst 59.1 s          |
| Retries used up by a crash      | 0                                                  |

## Results — after (30 Dec 2026)

Service code at commit `15f2002`: outbox (Day 14), fencing, stuck-job check, recovery limit
and faster heartbeats (Day 15), output fixes (Day 16). Same machine, same scripts, same settings.

| Test                            | Before                    | After                               |
| ------------------------------- | ------------------------- | ----------------------------------- |
| Jobs lost in a RabbitMQ restart | 564 of 1,000              | **0 of 1,000** (3 of 3 runs)        |
| Jobs lost after a worker kill   | 0 of 49                   | **0 of 50**                         |
| Recovery after a worker kill    | median 31 s, worst 59.1 s | median **15.9 s**, worst **21.7 s** |
| Retries used up by a crash      | 0                         | 0                                   |
| Submit response time, median    | 14.4 ms                   | 21.6 ms                             |
| Submit response time, p95       | 26.2 ms                   | 40.2 ms                             |

- **RabbitMQ restart:** jobs submitted during the outage now wait in the outbox and are sent once RabbitMQ is back.
- **Recovery:** heartbeat every 5 s with a 15 s expiry, and the monitor checks every 5 s, so worst case is about 15 + 5 s.
- **Submit got slower:** each submit now writes two rows (job + outbox), and the relay (every 500 ms) and monitor (every 5 s) add background database work on the same laptop. Trade-off: about 7 ms of median latency for zero lost jobs.

### 1. Submit test — `submit-test.js`

- k6 sends `POST /api/jobs` at a fixed 20 requests/second for 30 s (600 jobs), from inside the Compose network.
- Fixed arrival rate, so a slow server can't hide its slowness by receiving fewer requests.
- One warm-up run first (not saved), then 3 recorded runs. All requests returned 201.
- Timed with a custom `submit_duration` metric, so the login in `setup()` isn't included.

### 2. RabbitMQ crash test — `rabbit-crash-test.ps1`

- Submits 1,000 `echo crash` jobs one after another (about 24 s in total) and restarts RabbitMQ at job 300. Then waits up to 180 s.
- **Lost** = the API answered 201 but the job never left PENDING.
- What happened: every job submitted while RabbitMQ was down was saved in Postgres, but its message was never sent, and the client still got 201 (fault 1, dual write). Submitting ended before RabbitMQ was back, so the number equals the jobs submitted during the outage.
- The size of the number depends on submit speed and restart time. Compare runs only under the same settings.

### 3. Worker crash test — `worker-crash-test.ps1`

- 50 rounds. Each round submits `sleep 15 && echo done`, waits until it is RUNNING, kills that worker's container 3 s in (`docker kill`, a hard crash), and times how long until a different worker picks it up. Checked every 1 s, so accurate to about ±1 s.
- Recovery falls into two groups, about 25–33 s and about 50–60 s, depending on whether the monitor's 30-second check happens just before or just after the dead worker's heartbeat key expires.
- **Overwritten results:** not testable here. A killed worker can't write anything. Overwrites need a worker that is wrongly declared dead (fault 8).
- **Round 43:** the job wasn't killed. It started late. The worker received it at 04:09:16 but its claim only went through at 04:10:05, about 47 s later, and the job then finished normally. Cause unknown: likely CPU starvation while another worker container was starting, or a database wait. Recheck on Day 16. The saved file shows `lost: 1` because it was written before the script counted "never started" separately. Not a lost job.

## How to rerun

```powershell
docker compose up --build -d --scale worker=3
docker run --rm --network buildflow_default -v ${PWD}/benchmarks:/scripts grafana/k6 run -e RUN=1 /scripts/submit-test.js
powershell -ExecutionPolicy Bypass -File benchmarks\rabbit-crash-test.ps1
powershell -ExecutionPolicy Bypass -File benchmarks\worker-crash-test.ps1
```

Results go to `results/before/`. Use `-Label after` for the PowerShell scripts, and change the folder in `submit-test.js`, when measuring after a fix.
