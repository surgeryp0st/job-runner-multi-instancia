package io.github.surgeryp0st.jobrunner;

import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Roda as regras num PostgreSQL 16 de verdade, num container. Sem Docker, o teste é pulado. */
@Testcontainers(disabledWithoutDocker = true)
class ExclusaoMutuaPostgresTest extends ExclusaoMutuaContrato {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static PGSimpleDataSource ds;

    @BeforeAll
    static void conectar() {
        ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
    }

    @Override
    protected DataSource dataSource() {
        return ds;
    }
}
