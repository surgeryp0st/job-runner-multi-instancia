package io.github.surgeryp0st.jobrunner;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Instant;
import org.jboss.logging.Logger;

/** Passa cada disparo pelo {@link ExecutorExclusivo} e registra métricas e log. */
@ApplicationScoped
public class Disparador {

    private static final Logger LOG = Logger.getLogger(Disparador.class);

    private final ExecutorExclusivo executor;
    private final MeterRegistry metricas;

    public Disparador(ExecutorExclusivo executor, MeterRegistry metricas) {
        this.executor = executor;
        this.metricas = metricas;
    }

    public Resultado disparar(String job, Instant slot, ExecutorExclusivo.Tarefa tarefa) {
        Timer.Sample amostra = Timer.start(metricas);
        Resultado resultado;
        try {
            resultado = executor.executar(job, slot, tarefa);
        } catch (RuntimeException e) {
            LOG.errorf(e, "Erro ao disparar %s", job);
            metricas.counter("jobs.disparos", "job", job, "resultado", "ERRO_INFRA").increment();
            return null;
        }
        amostra.stop(metricas.timer("jobs.disparo.duracao", "job", job, "resultado", resultado.name()));
        metricas.counter("jobs.disparos", "job", job, "resultado", resultado.name()).increment();
        if (resultado == Resultado.EXECUTOU || resultado == Resultado.FALHOU) {
            LOG.infof("%s rodada %s: %s", job, slot, resultado);
        } else {
            LOG.debugf("%s rodada %s: %s", job, slot, resultado);
        }
        return resultado;
    }
}
