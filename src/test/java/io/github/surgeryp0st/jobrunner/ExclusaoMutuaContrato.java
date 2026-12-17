package io.github.surgeryp0st.jobrunner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Regras que o {@link ExecutorExclusivo} precisa cumprir num PostgreSQL de verdade. A subclasse só informa o
 * banco.
 */
abstract class ExclusaoMutuaContrato {

    private static final Instant RODADA = Instant.parse("2026-12-17T12:00:00Z");

    protected abstract DataSource dataSource();

    private ExecutorExclusivo replica(String nome) {
        return new ExecutorExclusivo(dataSource(), Clock.systemUTC(), nome);
    }

    @BeforeEach
    void limparBanco() throws SQLException {
        Flyway.configure().dataSource(dataSource()).load().migrate();
        try (Connection c = dataSource().getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM job_execucao");
            st.execute("UPDATE job_config SET ativo = TRUE, ultimo_slot = NULL");
        }
    }

    @Test
    void tresReplicasDisparandoJuntasExecutamCadaRodadaUmaVezSo() throws Exception {
        int rodadas = 25;
        List<ExecutorExclusivo> replicas = List.of(replica("r1"), replica("r2"), replica("r3"));
        AtomicInteger execucoesReais = new AtomicInteger();
        Map<Resultado, Integer> contagem = new EnumMap<>(Resultado.class);

        ExecutorService pool = Executors.newFixedThreadPool(replicas.size());
        try {
            for (int i = 0; i < rodadas; i++) {
                Instant slot = RODADA.plusSeconds(10L * i);
                CountDownLatch largada = new CountDownLatch(1);
                List<Future<Resultado>> futuros = new ArrayList<>();
                for (ExecutorExclusivo r : replicas) {
                    futuros.add(pool.submit(() -> {
                        largada.await();
                        return r.executar("relatorio", slot, () -> {
                            execucoesReais.incrementAndGet();
                            Thread.sleep(30);
                            return "ok";
                        });
                    }));
                }
                largada.countDown();
                int executaram = 0;
                for (Future<Resultado> f : futuros) {
                    Resultado res = f.get();
                    contagem.merge(res, 1, Integer::sum);
                    if (res == Resultado.EXECUTOU) {
                        executaram++;
                    }
                }
                assertEquals(1, executaram, "rodada " + i + " deveria rodar em exatamente uma réplica");
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(rodadas, execucoesReais.get());
        assertEquals(rodadas, contar("SELECT count(*) FROM job_execucao"));
        assertEquals(rodadas, contar("SELECT count(DISTINCT slot) FROM job_execucao"));
        assertEquals(rodadas * 2,
                contagem.getOrDefault(Resultado.LOCK_OCUPADO, 0) + contagem.getOrDefault(Resultado.JA_EXECUTADO, 0));
    }

    @Test
    void replicaAtrasadaNaoRepeteARodadaMesmoComOLockLivre() {
        assertEquals(Resultado.EXECUTOU, replica("r1").executar("relatorio", RODADA, () -> "ok"));
        // r1 já terminou e soltou o lock; r2 dispara atrasada para a mesma rodada.
        assertEquals(Resultado.JA_EXECUTADO, replica("r2").executar("relatorio", RODADA, () -> "não deveria rodar"));
        assertEquals(1, contar("SELECT count(*) FROM job_execucao"));
    }

    @Test
    void proximaRodadaRodaNormalmente() {
        assertEquals(Resultado.EXECUTOU, replica("r1").executar("relatorio", RODADA, () -> "ok"));
        assertEquals(Resultado.EXECUTOU, replica("r2").executar("relatorio", RODADA.plusSeconds(10), () -> "ok"));
        assertEquals(2, contar("SELECT count(*) FROM job_execucao"));
    }

    @Test
    void jobDesligadoNaoRoda() throws SQLException {
        try (Connection c = dataSource().getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE job_config SET ativo = FALSE WHERE nome = 'relatorio'");
        }
        assertEquals(Resultado.DESLIGADO, replica("r1").executar("relatorio", RODADA, () -> "ok"));
        assertEquals(0, contar("SELECT count(*) FROM job_execucao"));
    }

    @Test
    void falhaFicaNoHistoricoENaoERepetidaPorOutraReplica() {
        assertEquals(Resultado.FALHOU, replica("r1").executar("relatorio", RODADA, () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(Resultado.JA_EXECUTADO, replica("r2").executar("relatorio", RODADA, () -> "ok"));
        assertEquals(1, contar("SELECT count(*) FROM job_execucao WHERE resultado = 'FALHA' AND mensagem LIKE '%boom%'"));
    }

    @Test
    void jobsDiferentesNaoDisputamOMesmoLock() {
        assertEquals(Resultado.EXECUTOU, replica("r1").executar("relatorio", RODADA, () ->
                replica("r2").executar("limpeza", RODADA, () -> "ok").name()));
        assertEquals(2, contar("SELECT count(*) FROM job_execucao"));
    }

    private long contar(String sql) {
        try (Connection c = dataSource().getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
