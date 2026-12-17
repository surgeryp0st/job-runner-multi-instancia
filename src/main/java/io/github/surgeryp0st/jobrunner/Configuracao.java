package io.github.surgeryp0st.jobrunner;

import io.agroal.api.AgroalDataSource;
import jakarta.inject.Singleton;
import jakarta.enterprise.inject.Produces;
import java.time.Clock;
import org.eclipse.microprofile.config.inject.ConfigProperty;

public class Configuracao {

    @Produces
    @Singleton
    Clock relogio() {
        return Clock.systemUTC();
    }

    @Produces
    @Singleton
    ExecutorExclusivo executor(AgroalDataSource dataSource, Clock relogio, Replica replica) {
        return new ExecutorExclusivo(dataSource, relogio, replica.nome());
    }

    @Produces
    @Singleton
    Replica replica(@ConfigProperty(name = "replica.nome") String nome) {
        return new Replica(nome);
    }

    /** Nome desta instância. No Docker Compose é o hostname do container. */
    public record Replica(String nome) {
    }
}
