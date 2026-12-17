# Job Runner multi-instância

[![CI](https://github.com/surgeryp0st/job-runner-multi-instancia/actions/workflows/ci.yml/badge.svg)](https://github.com/surgeryp0st/job-runner-multi-instancia/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Como rodar **jobs agendados num serviço com várias réplicas sem executar a mesma rodada duas vezes**, usando
só o PostgreSQL que a aplicação já tem: lock consultivo (`pg_try_advisory_xact_lock`), registro da rodada,
chave liga/desliga no banco e um painel com o histórico.

![Painel com três réplicas dividindo as rodadas](docs/print.png)

## Rodar

```bash
docker compose up --build
```

Abra http://localhost:8080. O Compose sobe o PostgreSQL, **3 réplicas** da API e um nginx na frente. A cada
10 segundos as três disparam o job `relatorio` no mesmo instante, e o histórico mostra uma execução por rodada,
cada vez numa réplica. Para mudar o número de réplicas:

```bash
docker compose up --build --scale api=5
```

## O problema

Com `@Scheduled` (ou qualquer cron dentro da aplicação), cada réplica dispara o job por conta própria. Com 3
pods, o relatório sai 3 vezes, o e-mail vai 3 vezes e a cobrança roda 3 vezes.

## A solução, em três passos

Em cada disparo, dentro de **uma transação** (`ExecutorExclusivo`):

1. **`SELECT pg_try_advisory_xact_lock(hashtext('job-runner:relatorio'))`**
   Tenta o lock do job **sem esperar**. Se outra réplica estiver com ele, desiste na hora (`LOCK_OCUPADO`). O
   lock é solto sozinho no fim da transação, inclusive se a réplica morrer no meio, e nenhuma conexão fica parada
   esperando.

2. **Confere `ativo` e `ultimo_slot` em `job_config`**
   O lock sozinho **não basta**. Se a réplica A terminar rápido e soltar o lock, a réplica B, que disparou com
   alguns milissegundos de atraso, consegue o lock e roda a mesma rodada de novo. Por isso cada rodada é
   identificada pelo horário agendado (que é igual em todas as réplicas, porque o gatilho é cron) e quem chega
   depois vê que ela já foi feita (`JA_EXECUTADO`). Se o job estiver desligado, nada roda (`DESLIGADO`).

3. **Roda, grava o histórico e atualiza `ultimo_slot`**, tudo na mesma transação.

Como rede de segurança, `job_execucao` tem `UNIQUE (job, slot)`: mesmo com um bug no código, o banco recusa duas
execuções da mesma rodada.

```
réplica 1 ──┐ try_lock ✔ → rodada 12:00:10 não feita → executa → grava → commit (solta o lock)
réplica 2 ──┼ try_lock ✘ → LOCK_OCUPADO
réplica 3 ──┘ (atrasada) try_lock ✔ → rodada 12:00:10 já feita → JA_EXECUTADO
```

## Testes

`ExclusaoMutuaPostgresTest` sobe um **PostgreSQL 16 real com Testcontainers** e prova as regras:

- 3 réplicas disparando juntas em 25 rodadas: cada rodada roda **exatamente uma vez**;
- réplica atrasada, com o lock já livre, não repete a rodada;
- job desligado não roda; falha fica no histórico e não é repetida por outra réplica;
- jobs diferentes não disputam o mesmo lock.

Sem Docker na máquina, o teste é pulado. No CI ele roda sempre, e um segundo passo sobe o Compose com 3 réplicas e
confere no banco que nenhuma rodada se repetiu.

## Liga/desliga sem reiniciar

```bash
curl -X PUT localhost:8080/api/jobs/relatorio/ativo -H 'Content-Type: application/json' -d '{"ativo": false}'
```

Ou pela caixa de seleção no painel. A flag é lida a cada disparo.

## API e métricas

| Método | Caminho | O que faz |
|---|---|---|
| `GET` | `/api/jobs` | Jobs, se estão ligados e a última rodada |
| `PUT` | `/api/jobs/{nome}/ativo` | Liga ou desliga |
| `GET` | `/api/execucoes?job=&limite=` | Histórico |
| `GET` | `/api/execucoes/por-replica` | Rodadas executadas por réplica |
| `GET` | `/api/replica` | Qual réplica atendeu |
| `GET` | `/q/metrics` | Prometheus: `jobs_disparos_total{job,resultado}` e `jobs_disparo_duracao_seconds` |
| `GET` | `/q/health` | Health check |

## Limites, de propósito

- O job roda **dentro** da transação que segura o lock, então ocupa uma conexão enquanto roda. Para jobs de
  minutos ou horas, o melhor é usar o lock só para "reservar" a rodada e processar fora, em lotes.
- Quem garante "no máximo uma vez" é o banco. Se a réplica cair no meio, a transação volta e a rodada fica sem
  execução; a próxima rodada roda normalmente.
- As migrações do Flyway podem rodar em várias réplicas ao mesmo tempo, porque o próprio Flyway usa lock no banco.

## Stack

Quarkus 3 (Java 21) com Quartz, Agroal/JDBC, Flyway, Micrometer/Prometheus, SmallRye Health e OpenAPI;
PostgreSQL 16; JUnit 5 e Testcontainers; Docker Compose com nginx; GitHub Actions. O painel é um único HTML com
Vue 3, com tema claro e escuro.

## Licença

MIT
