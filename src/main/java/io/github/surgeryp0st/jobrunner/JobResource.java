package io.github.surgeryp0st.jobrunner;

import io.agroal.api.AgroalDataSource;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.Operation;

@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
public class JobResource {

    public record Job(String nome, String descricao, boolean ativo, Instant ultimoSlot) {
    }

    public record Execucao(long id, String job, Instant slot, String replica, Instant inicio, Instant fim,
            String resultado, String mensagem) {
    }

    public record PorReplica(String replica, long execucoes) {
    }

    public record Ativacao(boolean ativo) {
    }

    private final AgroalDataSource ds;
    private final Configuracao.Replica replica;

    public JobResource(AgroalDataSource ds, Configuracao.Replica replica) {
        this.ds = ds;
        this.replica = replica;
    }

    @GET
    @Path("replica")
    @Operation(summary = "Nome da réplica que atendeu esta requisição")
    public Configuracao.Replica replica() {
        return replica;
    }

    @GET
    @Path("jobs")
    @Operation(summary = "Jobs cadastrados e se estão ligados")
    public List<Job> jobs() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT nome, descricao, ativo, ultimo_slot FROM job_config ORDER BY nome");
             ResultSet rs = ps.executeQuery()) {
            List<Job> lista = new ArrayList<>();
            while (rs.next()) {
                lista.add(new Job(rs.getString(1), rs.getString(2), rs.getBoolean(3), instante(rs.getTimestamp(4))));
            }
            return lista;
        }
    }

    @PUT
    @Path("jobs/{nome}/ativo")
    @Consumes(MediaType.APPLICATION_JSON)
    @Operation(summary = "Liga ou desliga um job, sem reiniciar as réplicas")
    public Job ativar(@PathParam("nome") String nome, Ativacao ativacao) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE job_config SET ativo = ? WHERE nome = ?")) {
            ps.setBoolean(1, ativacao.ativo());
            ps.setString(2, nome);
            if (ps.executeUpdate() == 0) {
                throw new NotFoundException("Job não encontrado: " + nome);
            }
        }
        return jobs().stream().filter(j -> j.nome().equals(nome)).findFirst().orElseThrow();
    }

    @GET
    @Path("execucoes")
    @Operation(summary = "Últimas execuções, da mais recente para a mais antiga")
    public List<Execucao> execucoes(@QueryParam("job") String job, @QueryParam("limite") @DefaultValue("50") int limite)
            throws SQLException {
        String sql = "SELECT id, job, slot, replica, inicio, fim, resultado, mensagem FROM job_execucao"
                + (job == null || job.isBlank() ? "" : " WHERE job = ?") + " ORDER BY inicio DESC LIMIT ?";
        try (Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            if (job != null && !job.isBlank()) {
                ps.setString(i++, job);
            }
            ps.setInt(i, Math.clamp(limite, 1, 500));
            try (ResultSet rs = ps.executeQuery()) {
                List<Execucao> lista = new ArrayList<>();
                while (rs.next()) {
                    lista.add(new Execucao(rs.getLong(1), rs.getString(2), instante(rs.getTimestamp(3)),
                            rs.getString(4), instante(rs.getTimestamp(5)), instante(rs.getTimestamp(6)),
                            rs.getString(7), rs.getString(8)));
                }
                return lista;
            }
        }
    }

    @GET
    @Path("execucoes/por-replica")
    @Operation(summary = "Quantas rodadas cada réplica executou")
    public List<PorReplica> porReplica() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT replica, count(*) FROM job_execucao GROUP BY replica ORDER BY replica");
             ResultSet rs = ps.executeQuery()) {
            List<PorReplica> lista = new ArrayList<>();
            while (rs.next()) {
                lista.add(new PorReplica(rs.getString(1), rs.getLong(2)));
            }
            return lista;
        }
    }

    private static Instant instante(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
