# Mineirinho Achados — Curadoria, Automação & Analytics para Afiliados Mercado Livre

Sistema completo em **Java 25 + Spring Boot 3.5**, **Jsoup**, **PostgreSQL 16 + Flyway**, **Telegram Bot (Long Polling)** e **Thymeleaf** para operação profissional de afiliados do Mercado Livre — **100% independente de credenciais OAuth/API privada do Mercado Livre**.

---

## Principais Recursos

- **Radar Automático Público (Jsoup):** monitora periodicamente termos configuráveis (`monitored_targets`) e `/ofertas` no Mercado Livre Brasil com headers realistas, timeout de 10s e delay aleatório anti-429 (`2500ms–4500ms`).
- **Motor Anti-"Metade do Dobro" + Cooldown:** registra todo preço coletado em `price_history`, valida se o preço atual é menor ou igual ao menor valor dos últimos 30 dias e respeita cooldown configurável (`OFFER_COOLDOWN_DAYS`, padrão 7 dias).
- **Curadoria Human-in-the-Loop via Telegram:**
  - Restrito exclusivamente ao `TELEGRAM_ADMIN_CHAT_ID`.
  - **Modo Garimpo Rápido:** cole qualquer URL de anúncio do Mercado Livre no bot para extrair os dados na hora (ignorando cooldown/desconto mínimo) e abrir o card de curadoria.
  - **Publicação por Reply:** responda (Reply) ao card colando seu link oficial (`/sec/` ou `meli.la`) para gerar slug único, limpar título (máx. 65 chars), publicar automaticamente no Canal do Telegram e receber a **Copy WhatsApp** pronta para encaminhar ao Grupo VIP.
  - Comandos: `/start`, `/help`, `/buscar <termo>`, `/alvo_add <termo>`, `/alvo_del <id>`, `/alvos`, `/stats`.
- **Redirector HTTP 302 com Cache & Analytics LGPD (`GET /ir/{slug}`):** lookup em cache em memória (Caffeine), registro assíncrono (`@Async`) em `click_events` com hash SHA-256 salgado do IP (sem armazenar IP puro) e rastreamento por `?src=` (`tg`, `wpp`, `vitrine`, `direct`).
- **Vitrine Web Pública (`GET /`):** página mobile-first servida pelo Spring Boot + Thymeleaf com busca rápida, CTAs configuráveis para Grupo VIP WhatsApp e Canal Telegram, e grade responsiva das últimas 30 ofertas publicadas.

---

## Como Rodar com Docker Compose

### 1. Configure o arquivo `.env`

```bash
cp .env.example .env
```

Edite o `.env` preenchendo principalmente:
- `TELEGRAM_BOT_TOKEN` (obtido no `@BotFather`)
- `TELEGRAM_ADMIN_CHAT_ID` (seu chat privado, ex: via `@userinfobot`)
- `TELEGRAM_PUBLIC_CHANNEL_ID` (`@seucanal` ou `-100...`, com o bot adicionado como administrador)
- `APP_BASE_URL` (domínio público em produção, ex: `https://achados.seudominio.com.br`)
- `WHATSAPP_GROUP_URL` e `TELEGRAM_CHANNEL_URL` (para exibir os botões na Vitrine)

### 2. Suba o stack completo

```bash
docker compose up --build -d
```

### 3. Verifique os logs e a saúde da aplicação

```bash
docker compose logs -f app
curl http://localhost:8080/actuator/health
```

Acesse a Vitrine Web em: **http://localhost:8080/**

---

## Fluxo Operacional no Telegram

1. **Automático:** o Radar roda a cada 30 minutos (configurável em `RADAR_CRON`) e envia os melhores achados aprovados no seu privado.
2. **Sob demanda:** use `/buscar air fryer` para garimpar na hora, ou cole um link direto do Mercado Livre para criar um card manual.
3. **Publicação:** abra o anúncio pelo link do card, gere seu link na Barra de Afiliados do Mercado Livre e faça **Reply** no card colando o link `https://mercadolivre.com/sec/...` ou `https://meli.la/...`.
4. **Distribuição:** o bot publica automaticamente foto + copy no Canal do Telegram, atualiza a Vitrine Web e entrega a Copy WhatsApp pronta no seu privado.

---

## Estrutura de Pacotes

```text
src/main/java/br/com/mineirinho/achados/
├── bot/          # TelegramApiClient (RestClient), Long Polling Runner e TelegramBotHandler
├── config/       # AppProperties, HttpClientConfig, AsyncConfig, CacheConfig
├── controller/   # RedirectController (/ir/{slug}), VitrineController (/), GlobalExceptionHandler
├── domain/       # Entidades JPA (MonitoredTarget, PriceHistory, Offer, ClickEvent, OfferStatus)
├── dto/          # Records imutáveis (ScrapedProduct, StatsReport, TelegramDtos, OfferCardView)
├── repository/   # Spring Data JPA Repositories
├── scraper/      # MercadoLivreScraperService (Jsoup + fallback API pública)
└── service/      # PriceHistoryService, CopyFormatterService, OfferCurationService,
                  # OfferRadarScheduler, MonitoredTargetService, AnalyticsService, VitrineService
```

---

## Migrations Flyway

Todas as tabelas, índices e seeds iniciais ficam em `src/main/resources/db/migration`:
- `V1__create_initial_schema.sql`: cria `monitored_targets`, `price_history`, `offers` e `click_events` com índices e constraints.
- `V2__seed_monitored_targets.sql`: insere os termos iniciais (`fone bluetooth`, `smartwatch`, `air fryer`).

---

## Segurança ao Clonar (ex: Mac / IntelliJ)

- O arquivo `.env` está protegido no `.gitignore` e `.dockerignore` (nunca versionado).
- Após clonar o repositório em outra máquina, ative o hook de segurança contra vazamento de tokens e `.env`:

```bash
git config core.hooksPath .githooks
cp .env.example .env
```
