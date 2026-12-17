package io.github.surgeryp0st.jobrunner;

import io.agroal.api.AgroalDataSource;
import io.quarkus.scheduler.Scheduled;
import io.quarkus.scheduler.ScheduledExecution;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Dois jobs de exemplo. Todas as réplicas disparam os dois no mesmo horário (cron); o {@link Disparador} garante
 * que só uma execute cada rodada.
 */
@ApplicationScoped
public class JobsDeExemplo {

    private final Disparador disparador;
    private final AgroalDataSource dataSource;

    public JobsDeExemplo(Disparador disparador, AgroalDataSource dataSource) {
        this.disparador = disparador;
        this.dataSource = dataSource;
    }

    @Scheduled(identity = "relatorio", cron = "{jobs.relatorio.cron}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void relatorio(ScheduledExecution execucao) {
        disparador.disparar("relatorio", execucao.getScheduledFireTime(), () -> {
            int ms = ThreadLocalRandom.current().nextInt(1000, 3000);
            Thread.sleep(ms);
            if (ThreadLocalRandom.current().nextInt(10) == 0) {
                throw new IllegalStateException("falha simulada para aparecer no histórico");
            }
            return "Relatório gerado em " + ms + " ms";
        });
    }

    @Scheduled(identity = "limpeza", cron = "{jobs.limpeza.cron}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void limpeza(ScheduledExecution execucao) {
        disparador.disparar("limpeza", execucao.getScheduledFireTime(), () -> {
            try (Connection c = dataSource.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                         "DELETE FROM job_execucao WHERE inicio < now() - interval '1 day'")) {
                return ps.executeUpdate() + " registros antigos apagados";
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
    }
}
