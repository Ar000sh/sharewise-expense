# sharewise-expense

The **expense** service of ShareWise ("shared expenses made simple"), moved out of the modulith in [`Ar000sh/sharewise`](https://github.com/Ar000sh/sharewise). Port **8083**, database `sharewise_expense`, image `ghcr.io/ar000sh/sharewise-expense`.

Until the module is moved in, this repository holds the service template: layers, token check, Flyway, the messaging library and a ping example. How to move the module in: [`docs/MOVING.md`](docs/MOVING.md).

## Set up

```sh
# next to the sharewise repository: CLAUDE.md and the docs read ../sharewise
git clone https://github.com/Ar000sh/sharewise.git
git clone https://github.com/Ar000sh/sharewise-expense.git
cd sharewise-expense && git config core.hooksPath .githooks
cd ../sharewise && docker compose up -d db keycloak rabbitmq
```

## Commands

```sh
./mvnw verify              # all tests (Docker must run), formatter, layer rules
./mvnw spring-javaformat:apply
./mvnw spring-boot:run     # on port 8083, against the local Postgres, Keycloak and RabbitMQ
```
