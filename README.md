# LinkHub

**LinkHub** is a unified, security-first, high-performance desktop studio supporting **19 mainstream & domestic databases, vector engines, SSH/SFTP infrastructure, and cloud object storage** — engineered to surpass Navicat.

## Supported Data Sources (19 Live Engines)

| Category | Supported Engines |
| :--- | :--- |
| **Relational Databases (10)** | **MySQL**, **PostgreSQL**, **SQLite**, **Oracle**, **SQL Server**, **ClickHouse**, **达梦 DM (Dameng)**, **OceanBase** (MySQL & Oracle modes), **TiDB**, **人大金仓 KingbaseES** |
| **NoSQL Databases (3)** | **Redis / Valkey**, **MongoDB**, **Elasticsearch** |
| **Vector Databases (3)** | **Qdrant**, **Milvus** (v2 REST / Zilliz Cloud), **PgVector** |
| **Cloud Object Storage (2)** | **阿里云对象存储 OSS (Aliyun OSS)**, **腾讯云对象存储 COS (Tencent COS)** |
| **Remote Infrastructure (1)** | **SSH / SFTP** (WebGL `xterm.js` PTY terminal, SFTP online editor, Linux telemetry, and reusable encrypted SSH Bastion tunnels for any database) |

## Architecture Overview

- **Backend (`backend/`)** — **Java 21 LTS (Virtual Threads) + Spring Boot 3.4** 12-module SPI architecture:
  - `linkhub-common` & `linkhub-spi`: Unified domain contracts (`RdbmsDriver`, `NoSqlDriver`, `VectorDriver`, `ObjectStorageDriver`, `SshDriver`)
  - `linkhub-security`: **Argon2id + AES-256-GCM** credential vault with AAD tamper detection, **JSqlParser AST SQL Safety Guardrails**, automatic PII data masking, and **256-bit local IPC token + Origin authentication**
  - `linkhub-storage`: Local embedded **SQLite 3 (WAL mode + FTS5 full-text search)** with Flyway migrations and **SHA-256 hash-chained tamper-evident audit logs**
  - `linkhub-driver-rdbms`: HikariCP pooled streaming JDBC engine for all 10 relational databases
  - `linkhub-driver-nosql`: Lettuce (`SCAN`), MongoDB Sync Driver, and Java 21 `HttpClient` Elasticsearch REST DSL driver
  - `linkhub-driver-vector`: Qdrant, Milvus v2 REST, and PostgreSQL PgVector engines
  - `linkhub-driver-objectstorage`: Official Aliyun OSS SDK & Tencent Cloud COS SDK (Bucket manager, hierarchical prefix browser, inline Monaco text/image preview & edit, upload, delete, time-limited pre-signed URLs)
  - `linkhub-driver-ssh`: Apache MINA SSHD PTY shell, SFTP browser, telemetry, and local port-forwarding tunnel manager
- **Frontend (`frontend/`)** — **React 19 + TypeScript 5 + Vite 6 + Tailwind CSS v4**:
  - Obsidian Dark & Porcelain Light desktop studio themes
  - Monaco SQL IDE with **Visual EXPLAIN Plan Tree** & full-table-scan bottleneck diagnostics
  - `@tanstack/react-virtual` high-performance data grid with **PK-backed inline cell editing**, PII masking, and CSV/JSON export
  - **Interactive ER Diagram Studio** (`@xyflow/react` + Mermaid/JSON export) & **Cross-Database Schema Diff & Migration Planner**
  - **2D PCA Vector Space Scatter Map** for Qdrant / Milvus / PgVector, **Cloud Object Storage Workbench** (Aliyun OSS & Tencent COS), `xterm.js` SSH/SFTP workbench, **Streaming Batch Data Import/Export**, and `⌘K` SQLite FTS5 command palette
- **Desktop Host (`desktop/`)** — **Tauri 2 (Rust)**:
  - Spawns the Java 21 backend as a managed Sidecar bound strictly to `127.0.0.1` on an ephemeral port with a per-launch CSPRNG 256-bit IPC token.

## Quick Start (Development)

### 1. Run Backend Tests & Start Java 21 Engine
```bash
cd backend
mvn -B test
mvn -pl linkhub-server spring-boot:run
```
The engine binds strictly to `http://127.0.0.1:18420` and seeds an interactive local SQLite sandbox (`Commerce Analytics` & `Billing Ledger Replica (PROD Read-Only)`).

### 2. Start React 19 Studio UI
```bash
cd frontend
npm install
npm run dev
```

### 3. Build Desktop Package Locally (Tauri 2 + Bundled JRE)
```bash
cd backend && mvn -B package -DskipTests
cd .. && python3 scripts/prepare-desktop-bundle.py
cd desktop && npx @tauri-apps/cli build
```

### 4. Automated Cross-Platform Release CI (GitHub Actions)
- **Tag Release (Automatic)**: Push any version tag matching `v*` (e.g. `git tag v0.2.0 && git push origin v0.2.0`) to automatically build macOS (Apple Silicon & Intel `.dmg`), Windows (`.exe` / `.msi`), and Linux (`.AppImage` / `.deb`) installers with a self-contained `jlink` JDK 21 JRE and publish them to **GitHub Releases → Assets**.
- **Manual Build**: Run **Actions → Release LinkHub Desktop → Run workflow** to trigger on-demand builds into **Actions Artifacts** (or optionally publish a Release).

