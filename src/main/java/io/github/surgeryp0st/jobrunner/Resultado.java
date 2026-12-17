package io.github.surgeryp0st.jobrunner;

/** O que aconteceu num disparo do job nesta réplica. */
public enum Resultado {
    /** Esta réplica pegou o lock e rodou o job com sucesso. */
    EXECUTOU,
    /** Esta réplica pegou o lock, rodou o job e ele lançou erro. */
    FALHOU,
    /** Outra réplica está com o lock neste momento. */
    LOCK_OCUPADO,
    /** Outra réplica já rodou esta rodada (mesmo horário agendado). */
    JA_EXECUTADO,
    /** O job está desligado no banco. */
    DESLIGADO
}
