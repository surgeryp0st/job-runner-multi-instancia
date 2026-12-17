package io.github.surgeryp0st.jobrunner;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * Roda um job em no máximo uma réplica por rodada, usando só o PostgreSQL que a aplicação já tem.
 *
 * <p>Em cada disparo, dentro de uma transação:
 * <ol>
 *   <li>{@code pg_try_advisory_xact_lock}: tenta o lock do job sem esperar. Se outra réplica estiver com ele,
 *       desiste na hora ({@link Resultado#LOCK_OCUPADO}). O lock é liberado sozinho no fim da transação, mesmo se
 *       a réplica cair.</li>
 *   <li>Lê {@code ativo} e {@code ultimo_slot} em {@code job_config}. Se o job estiver desligado, ou se esta
 *       rodada (o horário agendado) já tiver sido executada por outra réplica, não faz nada. Este passo é
 *       necessário porque o lock sozinho não basta: uma réplica que dispare um pouco atrasada, depois que a
 *       primeira terminou e soltou o lock, conseguiria o lock e rodaria a mesma rodada de novo.</li>
 *   <li>Roda o job, grava o histórico e atualiza {@code ultimo_slot}, tudo na mesma transação.</li>
 * </ol>
 *
 * <p>Não depende de Quarkus: recebe um {@link DataSource} e pode ser testado com JDBC puro.
 */
public class ExecutorExclusivo {

    /** Trabalho do job. Pode lançar exceção; ela vira um registro de FALHA no histórico. */
    @FunctionalInterface
    public interface Tarefa {
        String executar() throws Exception;
    }

    private final DataSource dataSource;
    private final Clock relogio;
    private final String replica;

    public ExecutorExclusivo(DataSource dataSource, Clock relogio, String replica) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.relogio = Objects.requireNonNull(relogio);
        this.replica = Objects.requireNonNull(replica);
    }

    /**
     * @param job  nome do job em {@code job_config}
     * @param slot horário agendado desta rodada; é igual em todas as réplicas para o mesmo disparo
     */
    public Resultado executar(String job, Instant slot, Tarefa tarefa) {
        Instant rodada = slot.truncatedTo(ChronoUnit.SECONDS);
        try (Connection conexao = dataSource.getConnection()) {
            boolean autoCommit = conexao.getAutoCommit();
            conexao.setAutoCommit(false);
            try {
                Resultado r = executarNaTransacao(conexao, job, rodada, tarefa);
                conexao.commit();
                return r;
            } catch (SQLException | RuntimeException e) {
                conexao.rollback();
                throw e;
            } finally {
                conexao.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Erro de banco ao executar o job " + job, e);
        }
    }

    private Resultado executarNaTransacao(Connection c, String job, Instant rodada, Tarefa tarefa) throws SQLException {
        if (!tentarLock(c, job)) {
            return Resultado.LOCK_OCUPADO;
        }
        Boolean ativo = null;
        Timestamp ultimoSlot = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT ativo, ultimo_slot FROM job_config WHERE nome = ?")) {
            ps.setString(1, job);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    ativo = rs.getBoolean(1);
                    ultimoSlot = rs.getTimestamp(2);
                }
            }
        }
        if (ativo == null) {
            throw new IllegalArgumentException("Job não cadastrado em job_config: " + job);
        }
        if (!ativo) {
            return Resultado.DESLIGADO;
        }
        if (ultimoSlot != null && !ultimoSlot.toInstant().isBefore(rodada)) {
            return Resultado.JA_EXECUTADO;
        }

        Instant inicio = relogio.instant();
        String mensagem;
        Resultado resultado;
        try {
            mensagem = tarefa.executar();
            resultado = Resultado.EXECUTOU;
        } catch (Exception e) {
            mensagem = e.getClass().getSimpleName() + ": " + e.getMessage();
            resultado = Resultado.FALHOU;
        }
        Instant fim = relogio.instant();

        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO job_execucao (job, slot, replica, inicio, fim, resultado, mensagem)
                VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
            ps.setString(1, job);
            ps.setTimestamp(2, Timestamp.from(rodada));
            ps.setString(3, replica);
            ps.setTimestamp(4, Timestamp.from(inicio));
            ps.setTimestamp(5, Timestamp.from(fim));
            ps.setString(6, resultado == Resultado.EXECUTOU ? "SUCESSO" : "FALHA");
            ps.setString(7, mensagem == null ? null : limitar(mensagem, 500));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE job_config SET ultimo_slot = ? WHERE nome = ?")) {
            ps.setTimestamp(1, Timestamp.from(rodada));
            ps.setString(2, job);
            ps.executeUpdate();
        }
        return resultado;
    }

    private static boolean tentarLock(Connection c, String job) throws SQLException {
        // hashtext() transforma o nome num inteiro; cada job tem o seu lock.
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtext(?))")) {
            ps.setString(1, "job-runner:" + job);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static String limitar(String texto, int max) {
        return texto.length() <= max ? texto : texto.substring(0, max);
    }
}
