# LinkHub

**LinkHub** is a unified, security-first, high-performance desktop studio supporting mainstream **relational databases (RDBMS)**, **NoSQL**, **vector databases**, and **SSH / SFTP remote infrastructure** — engineered to surpass traditional clients like Navicat.

## Architecture Overview

- **Backend (`backend/`)** — **Java 21 LTS (Virtual Threads) + Spring Boot 3.4** multi-module SPI architecture:
  - `linkhub-common` & `linkhub-spi`: Unified domain models and pluggable driver contracts (`RdbmsDriver`, `NoSqlDriver`, `VectorDriver`, `SshDriver`)
  - `linkhub-security`: **Argon2id + AES-256-GCM** credential vault with AAD tamper detection, **JSqlParser AST SQL Safety Guardrails**, automatic PII data masking, and **256-bit local IPC token + Origin authentication**
  - `linkhub-storage`: Local embedded **SQLite 3 (WAL mode + FTS5 full-text search)** with Flyway migrations and **SHA-256 hash-chained tamper-evident audit logs**
  - `linkhub-driver-rdbms`: HikariCP pooled streaming JDBC engine for **MySQL, PostgreSQL, SQLite** with row-bound OOM protection, millisecond query cancellation, EXPLAIN plans, and schema/DDL inspection
  - `linkhub-driver-nosql`: Lettuce cursor-safe (`SCAN`) driver for **Redis / Valkey**
  - `linkhub-driver-vector`: Java 21 `HttpClient` engine for **Qdrant** collection inspection & ANN similarity search
  - `linkhub-driver-ssh`: **Apache MINA SSHD** interactive PTY shell (WebSocket), SFTP file browser/editor, live Linux telemetry, and reusable encrypted local port-forwarding tunnels
- **Frontend (`frontend/`)** — **React 19 + TypeScript 5 + Vite 6 + Tailwind CSS v4**:
  - Obsidian Dark & Porcelain Light desktop studio themes
  - **Monaco Editor** SQL IDE (`⌘↵` run, SQL formatting, EXPLAIN, high-risk AST confirmation modal)
  - **Virtualized Data Grid** (`@tanstack/react-virtual`) with PII redaction badges, cell inspector, and CSV/JSON export
  - **xterm.js** interactive SSH terminal + live server telemetry + inline SFTP remote file editor
  - **`⌘K` Command Palette** powered by SQLite FTS5 across connections, scripts, and query history
- **Desktop Host (`desktop/`)** — **Tauri 2 (Rust)**:
  - Spawns the Java 21 backend as a managed Sidecar bound strictly to `127.0.0.1` on an ephemeral port with a per-launch CSPRNG 256-bit IPC token.

## Quick Start (Development)

### 1. Start the Java 21 Engine
```bash
cd backend
mvn -B test
mvn -pl linkhub-server spring-boot:run
```
The engine binds strictly to `http://127.0.0.1:18420` and automatically initializes a local SQLite demo sandbox (`Commerce Analytics` & `Billing Ledger Replica (PROD Read-Only)`).

### 2. Start the React 19 Studio UI
```bash
cd frontend
npm install
npm run dev
```
Open `http://127.0.0.1:5173` (or launch via Tauri 2 desktop wrapper in `desktop/`).

### 3. Build Desktop Package (Tauri 2)
```bash
cd backend && mvn -B package -DskipTests
cd ../desktop/src-tauri && cargo build --release
```
