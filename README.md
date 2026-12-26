# BuildFlow

A distributed build orchestration platform — a mini CI/CD system like Jenkins or GitHub Actions.
Users submit build jobs through a REST API; jobs are queued in RabbitMQ and executed by
independent worker services that report status and output back to PostgreSQL.

## Architecture

```
Client ──JWT──▶ api-service ──▶ PostgreSQL
                    │
                    ▼ (job ID)
                RabbitMQ (build.exchange → job.queue)
                    │
                    ▼
              worker-service ──▶ runs command ──▶ updates PostgreSQL
```

## Tech stack

| Layer                | Technology                     |
| -------------------- | ------------------------------ |
| Language / framework | Java 21, Spring Boot 4         |
| Auth                 | Spring Security, JWT, BCrypt   |
| Database             | PostgreSQL 16, Spring Data JPA |
| Messaging            | RabbitMQ                       |
| Build                | Maven (multi-module)           |
| Testing              | JUnit 5                        |

## What works so far (MVP)

- Register / login, JWT-protected endpoints, role-based admin endpoint
- Users can create and view only their own jobs
- Job is published to RabbitMQ only after the database commit succeeds
- Worker claims jobs atomically (PENDING → RUNNING), so a job never runs twice
- Worker executes the command, captures output and exit code, marks SUCCESS / FAILED
- Configurable job timeout; output capped to the last 64 KB
- Jobs wait safely in the queue if no worker is running

## How to run

**Prerequisites:** Docker Desktop

```powershell
copy .env.example .env      # then fill in real values
docker compose up --build -d --scale worker=3
```

API: http://localhost:8080 · RabbitMQ UI: http://localhost:15672

## API

| Method | Endpoint         | Auth | Description                   |
| ------ | ---------------- | ---- | ----------------------------- |
| POST   | `/auth/register` | —    | Create account                |
| POST   | `/auth/login`    | —    | Returns JWT                   |
| POST   | `/api/jobs`      | JWT  | Submit a job                  |
| GET    | `/api/jobs`      | JWT  | List your jobs                |
| GET    | `/api/jobs/{id}` | JWT  | Job status, output, exit code |

**Example job:**

```json
{
  "repoUrl": "https://github.com/x/y",
  "branch": "main",
  "command": "echo hello"
}
```

## Roadmap

- [x] Redis caching for job status
- [x] Retries with backoff + dead-letter queue
- [x] Worker heartbeats and crash recovery
- [x] Docker Compose with multiple workers
- [ ] Swagger docs and Actuator metrics
