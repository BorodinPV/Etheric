# Etheric

OAuth 2.0 / OIDC **Authorization Server** на Quarkus 3.40 LTS: Authorization Code + PKCE, refresh, introspection, revocation.

| Документ | Для кого |
|----------|----------|
| [docs/IntegrationGuide.md](docs/IntegrationGuide.md) | Интеграция клиентских приложений, OAuth-поток, Admin API |
| [docs/Etheric.md](docs/Etheric.md) | Архитектура и статус реализации |

---

## Быстрый старт

**Нужно:** [Docker Desktop](https://www.docker.com/products/docker-desktop/) (PostgreSQL + Redis).

```bash
./mvnw -Pdev quarkus:dev          # Linux/macOS
./scripts/linux/dev.sh            # Linux (скрипт)
.\scripts\windows\dev.ps1         # Windows
```

Профиль `-Pdev` поднимает `docker compose up -d --wait` автоматически. Сервер: **http://localhost:8080**

| Сервис | Адрес | Учётка |
|--------|-------|--------|
| PostgreSQL | `localhost:5432` | `etheric` / `etheric`, БД `etheric` |
| Redis | `localhost:6379` | без пароля |

При первом старте Flyway создаёт схему; `DevSeedService` (только `%dev`) сбрасывает dev-данные и создаёт клиента, пользователей и membership.

### Dev-учётки

| Назначение | Значение |
|------------|----------|
| OAuth-пользователь | `user` / `password` |
| Admin Console | `admin` / `admin` (роль `admin`) |
| OAuth-клиент (SPA) | `test-client` / `secret` (секрет не уходит из браузера; вход через PKCE) |
| OAuth-клиент (BFF) | `confidential-demo` / `confidential-secret` (секрет только на бэкенде демо) |
| OAuth-клиент (Veles web) | `veles-frontend` (public PKCE, `require_membership=false`) |
| Admin API key | `dev-admin-key` (`X-Admin-Api-Key`) |

> По умолчанию пользователь должен быть **привязан к клиенту** (membership), иначе authorize/login вернёт `access_denied`. У клиента можно выключить `require_membership` — тогда войдёт любой enabled-пользователь. Dev seed привязывает `user` и `admin` к `test-client` и `confidential-demo`. `veles-frontend` — public PKCE без membership (как SPA-демо).
>
> Membership выдаёт администратор (Admin Console или Admin API) **или** регистрация, начатая из клиента: если пользователь создал аккаунт через «Create account» приложения, он привязывается к клиенту этого приложения. Регистрация без клиента (просто `/register`) привязки не создаёт — такого пользователя назначает администратор. Пока регистрация открыта, `require_membership` не закрывает клиент от новых пользователей: для этого отключите регистрацию (`ETHERIC_REGISTRATION_ENABLED=false`).

---

## Admin Console

**http://localhost:8080/admin/console** — вход `admin` / `admin`.

- Клиенты и пользователи (CRUD, credentials, secret regeneration)
- **Membership** — какие пользователи могут авторизоваться через какого клиента
- **Настройки клиента** — OAuth cookie, TTL токенов и сессии (у каждого клиента свои)
- **Язык:** English / Русский (cookie `ADMIN_LOCALE`)

JSON Admin API (`/admin/clients`, `/admin/users`) — заголовок `X-Admin-Api-Key` (в dev: `dev-admin-key`). Подробности — [IntegrationGuide §2](docs/IntegrationGuide.md).

---

## Демо-клиенты

Нужен запущенный Etheric (`./scripts/linux/dev.sh`, `./scripts/macos/dev.sh` или `.\scripts\windows\dev.ps1`). Вход: `user` / `password`.

| Демо | URL | Тип | Секрет |
|------|-----|-----|--------|
| [SPA (PKCE)](examples/spa-demo) | [http://localhost:5173](http://localhost:5173) | Public client | нет в браузере |
| [Confidential BFF](examples/confidential-demo) | [http://localhost:5174](http://localhost:5174) | Confidential client | только на Node-бэкенде |

SPA-демо (`test-client`) — `require_membership=false`, на дашборде видны клеймы **access token**. Confidential-демо по-прежнему требует membership.

```bash
./scripts/linux/spa-demo.sh            # public + PKCE
./scripts/linux/confidential-demo.sh   # BFF + client_secret
./scripts/macos/spa-demo.sh            # public + PKCE
./scripts/macos/confidential-demo.sh   # BFF + client_secret
```

```powershell
.\scripts\windows\spa-demo.ps1
.\scripts\windows\confidential-demo.ps1
```

---

## Эндпоинты

| Группа | Пути |
|--------|------|
| OAuth / OIDC | `/authorize`, `/login`, `/consent`, `/token`, `/logout`, `/error` |
| Токены | `POST /introspect`, `POST /revoke`, `GET /.well-known/jwks.json` |
| Admin API | `/admin/clients`, `/admin/users` (+ `X-Admin-Api-Key`) |
| Admin Console | `/admin/console/**` (cookie `ADMIN_SESSION`, роль `admin`) |
| Health | `/health/live`, `/health/ready` (PostgreSQL + Redis) |

---

## Хранение и политики

| PostgreSQL | Redis |
|------------|-------|
| Клиенты, пользователи, membership, **consent** (`user_consents`), backup auth codes | Сессии, коды, токены, request state, consent cache, admin sessions |

TTL токенов и имя OAuth cookie хранятся **у каждого клиента** (Admin Console → Settings клиента). При создании клиента подставляются значения из `etheric.jwt.*` / `etheric.session.*` в `application.properties`.

Прочее: PKCE (**S256 only** — plain rejected), OIDC `id_token`, refresh rotation, remember consent, rate limit на `/authorize`/`/login`/`/token`/`/consent`, RS256 JWT + JWKS.

`scope` принимается по RFC 6749 §3.3 — список через пробел в одном параметре (`scope=openid profile`); повторение параметра тоже поддерживается.

---

## Security & production

| Topic | Notes |
|-------|-------|
| **Consent** | Persisted in **PostgreSQL** (`user_consents`); Redis is a TTL cache only |
| **Token storage** | Access/refresh tokens, codes, sessions in **Redis** — use persistent Redis in prod |
| **Rate limits** | `/authorize`, `/login`, `/token`, `/consent` (POST) — по IP клиента; see `etheric.rate-limit.*` |
| **PKCE** | **S256 only**; `plain` is rejected at authorize and token |
| **Public clients** | No `client_secret` in the browser; use PKCE + backend BFF for introspection/revocation (see [spa-demo](examples/spa-demo)) |
| **Authorize errors** | Неизвестный/отключённый клиент или незарегистрированный `redirect_uri` → страница ошибки Etheric, **без** редиректа (RFC 6749 §4.1.2.1) |
| **Introspection** | Токен активен, только пока есть в Redis и не отозван. Одной верной подписи JWT недостаточно: отозванные и поддельные токены, а также `id_token` → `active: false` |
| **Auth code** | Одноразовый атомарно: код погашается в момент первого использования, повторный обмен даёт `invalid_grant` |
| **Отзыв доступа** | Отключение пользователя и смена пароля завершают его сессии и отзывают все выданные токены. Проверки `enabled` и membership выполняются на каждом `/authorize`, `/consent` и `/token` |
| **Admin Console** | Роль `admin` и `enabled` перепроверяются на каждом запросе: снятие роли действует сразу, а не после истечения сессии |
| **Security headers** | На каждом ответе: `Cache-Control: no-store`, строгий `Content-Security-Policy` (без `unsafe-inline`; без `form-action` — формы согласия и регистрации завершаются переходом на домен приложения, а браузеры проверяют эту директиву на таком редиректе), `X-Frame-Options: DENY` и `frame-ancestors 'none'` — страницы нельзя встроить в iframe (защита consent от clickjacking), `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin`. HSTS — только по HTTPS |

---

## Production

```bash
./mvnw package -Pprod -DskipTests
java -Dquarkus.profile=prod -jar target/quarkus-app/quarkus-run.jar
```

**Обязательные env** (см. [`.env.example`](.env.example)):

| Переменная | Назначение |
|------------|------------|
| `ETHERIC_DB_*` | PostgreSQL (reactive + JDBC для Flyway) |
| `ETHERIC_REDIS_URL` | Redis |
| `ETHERIC_ADMIN_API_KEY` | Admin API (≠ `change-me-admin-key`) |
| `ETHERIC_JWT_ISSUER` | Claim `iss` (публичный URL auth server) |
| `ETHERIC_JWT_PRIVATE_KEY_LOCATION` | Путь к PEM приватного ключа подписи — файл вне репозитория и jar |
| `ETHERIC_JWT_PUBLIC_KEY_LOCATION` | Путь к PEM публичного ключа |

Опционально: `ETHERIC_CORS_ENABLED`, `ETHERIC_CORS_ORIGINS` (явные origins, не `*` с credentials), `ETHERIC_REGISTRATION_ENABLED` (самостоятельная регистрация, по умолчанию `true`), `ETHERIC_PROXY_ADDRESS_FORWARDING` (см. Rate limit).

`ProductionConfigValidator` (`prod`) завершит процесс при дефолтном admin key, localhost БД/Redis, слабом пароле БД, небезопасном CORS, а также если ключ подписи JWT — throwaway (ephemeral) или загружен из classpath, т.е. упакован в jar. Dev seed **не** работает в prod — регистрируйте клиентов/пользователей через Admin API или Console.

**Чеклист:** HTTPS, сильные секреты, собственная пара ключей вне репозитория, JWT issuer = публичный URL, CORS только при необходимости.

### Ключи подписи JWT

Приватный ключ подписывает все access/refresh/id токены, поэтому он не хранится в репозитории (любая папка `keys/` в `.gitignore`).

```bash
# Dev: локальная пара в корне проекта, чтобы токены переживали перезапуск.
# Папка лежит вне src/, поэтому ключ не попадает ни в target/, ни в jar.
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out keys/private.pem
openssl pkey -in keys/private.pem -pubout -out keys/public.pem
```

| Режим | Откуда ключ |
|-------|-------------|
| dev / test | `etheric.jwt.private-key-location` (по умолчанию `keys/private.pem` относительно рабочей папки) или throwaway-пара, если файлов нет — токены живут до перезапуска |
| prod | **только** файлы, заданные `ETHERIC_JWT_PRIVATE_KEY_LOCATION` / `ETHERIC_JWT_PUBLIC_KEY_LOCATION` (например, смонтированный secret). Без них процесс не стартует |

Пара проверяется при старте: публичный ключ должен соответствовать приватному. Ротация нескольких ключей не поддерживается — в JWKS один ключ, поэтому смена пары делает все ранее выданные токены недействительными.

---

## Конфигурация

Основной файл: `src/main/resources/application.properties`.

| Свойство | Env | По умолчанию |
|----------|-----|--------------|
| `etheric.admin.api-key` | `ETHERIC_ADMIN_API_KEY` | `change-me-admin-key` |
| `etheric.jwt.*-lifetime` | — | access 3600 с, refresh 7 д, code 600 с, session 8 ч |
| `etheric.jwt.issuer` | `ETHERIC_JWT_ISSUER` | `etheric` |
| `etheric.jwt.private-key-location` / `public-key-location` | `ETHERIC_JWT_PRIVATE_KEY_LOCATION` / `ETHERIC_JWT_PUBLIC_KEY_LOCATION` | `keys/private.pem` / `keys/public.pem` (в prod — обязательные) |
| `etheric.jwt.allow-ephemeral-keys` | — | `false`; `true` в `%dev` и `%test` |
| `etheric.registration.enabled` | `ETHERIC_REGISTRATION_ENABLED` | `true` |
| `quarkus.http.proxy.proxy-address-forwarding` | `ETHERIC_PROXY_ADDRESS_FORWARDING` | `false` |
| `etheric.security.hsts-max-age-seconds` | `ETHERIC_HSTS_MAX_AGE_SECONDS` | `0`; в `prod` — `31536000` (год). Заголовок `Strict-Transport-Security` отдаётся только по HTTPS |
| `etheric.session.cookie.secure` | — | `true` (`false` в `%dev`) |
| `etheric.rate-limit.*` | — | см. properties |
| `quarkus.http.cors*` | `ETHERIC_CORS_*` | выкл. в prod, localhost в `%dev` |

Native: `./mvnw package -Dnative` (GraalVM) → `target/Etheric-*-runner`.

### Rate limit за reverse proxy

Лимиты считаются по IP клиента из соединения. Заголовок `X-Forwarded-For` из запроса **не** читается: клиент может его подделать и обойти лимит. Если сервер стоит за reverse proxy, включите `ETHERIC_PROXY_ADDRESS_FORWARDING=true` — тогда Quarkus сам берёт адрес клиента из заголовков прокси. Включайте только за доверенным прокси, который перезаписывает `X-Forwarded-For`.

---

## Тесты

Нужен запущенный Docker. `mvn test` поднимает compose автоматически; `-DskipDockerCompose=true` — если контейнеры уже up (тогда они и не останавливаются после прогона).

```bash
./mvnw test
```

Тесты используют ту же БД и Redis, что dev-профиль (`localhost:5432`, `localhost:6379`). Тот же набор гоняет GitHub Actions (`.github/workflows/ci.yml`).

Admin API key в `%test`: `test-admin-key`.
