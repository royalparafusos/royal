package br.com.royal.pontos.service;

import br.com.royal.pontos.db.Db;
import br.com.royal.pontos.db.DbException;
import br.com.royal.pontos.util.Formatos;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Aviso por WhatsApp X dias (padrão 15) antes de os pontos do cliente vencerem.
 *
 * Dois modos:
 *  - MANUAL: o programa lista quem precisa ser avisado e abre o WhatsApp com a mensagem pronta (é só apertar enviar);
 *  - API: envio 100% automático pela API oficial do WhatsApp (Meta), com um modelo de mensagem aprovado.
 * Cada vencimento é avisado uma vez só (tabela avisos_vencimento), mesmo com vários computadores.
 */
public final class AvisoVencimento {

    public static final String ATIVO = "aviso_venc_ativo";
    public static final String DIAS = "aviso_venc_dias";
    public static final String MODO = "aviso_venc_modo";             // MANUAL | API
    public static final String TEXTO = "aviso_venc_texto";
    public static final String WA_TOKEN = "whatsapp_token";
    public static final String WA_NUMERO_ID = "whatsapp_numero_id";
    public static final String WA_MODELO = "whatsapp_modelo";
    public static final String WA_IDIOMA = "whatsapp_modelo_idioma";

    public static final String TEXTO_PADRAO = """
            Olá, {nome}! 👑
            Aqui é da *Royal Parafusos e EPIs*.

            Você tem *{pontos} pontos* no Royal Pontos que vencem em *{data}*.
            Passe na loja e troque por um prêmio antes que eles expirem!

            Consulte seu saldo e os prêmios: {link}
            📍 R. Mendo Corrêa, 434 - Panorama · 🕖 07:00 às 17:30""";

    private AvisoVencimento() {}

    public record Pendente(long clienteId, String nome, String telefone, long pontos, LocalDate vence) {}

    public record ResultadoEnvio(int enviados, int falhas, String ultimoErro) {}

    public static boolean ativo() { return !"false".equals(Config.get(ATIVO)); }
    public static int dias() {
        try { return Math.max(1, Integer.parseInt(Config.get(DIAS).trim())); } catch (Exception e) { return 15; }
    }
    public static boolean modoApi() { return "API".equals(Config.get(MODO)); }
    public static boolean apiConfigurada() {
        return !Config.get(WA_TOKEN).isBlank() && !Config.get(WA_NUMERO_ID).isBlank() && !Config.get(WA_MODELO).isBlank();
    }

    /**
     * Clientes com pontos que vencem nos próximos N dias e ainda não foram avisados desse vencimento.
     * "vence" é a data do primeiro vencimento; "pontos" soma tudo que vence até hoje + N dias.
     */
    public static List<Pendente> pendentes() {
        LocalDate hoje = LocalDate.now();
        LocalDate limite = hoje.plusDays(dias());
        List<Pendente> todos = Db.lista("""
                SELECT c.id, c.nome, c.telefone, SUM(m.pontos_restantes) AS pts, MIN(m.expira_em) AS vence
                  FROM movimentos m JOIN clientes c ON c.id = m.cliente_id
                 WHERE c.ativo = TRUE AND m.pontos_restantes > 0 AND m.estornado = FALSE
                   AND m.expira_em IS NOT NULL AND m.expira_em >= ? AND m.expira_em <= ?
                 GROUP BY c.id, c.nome, c.telefone
                 ORDER BY MIN(m.expira_em), c.nome""",
                rs -> new Pendente(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getObject(5, LocalDate.class)),
                hoje, limite);
        List<Pendente> r = new ArrayList<>();
        for (Pendente p : todos) {
            if (p.pontos() <= 0 || Formatos.digitos(p.telefone()).length() < 10) continue;
            long ja = Db.numero("SELECT COUNT(*) FROM avisos_vencimento WHERE cliente_id = ? AND vence_em = ?", p.clienteId(), p.vence());
            if (ja == 0) r.add(p);
        }
        return r;
    }

    public static String mensagem(Pendente p) {
        String t = Config.get(TEXTO);
        if (t.isBlank()) t = TEXTO_PADRAO;
        String link = Config.get(Config.LINK_CONSULTA);
        return t.replace("{nome}", Formatos.primeiroNome(p.nome()))
                .replace("{pontos}", Formatos.numero(p.pontos()))
                .replace("{data}", Formatos.data(p.vence()))
                .replace("{link}", link == null ? "" : link);
    }

    /** Registra que o cliente foi avisado deste vencimento (não aparece mais na lista). */
    public static void marcarAvisado(Pendente p, String canal) {
        try {
            Db.executar("INSERT INTO avisos_vencimento(cliente_id, vence_em, pontos, canal, usuario_id, enviado_em) VALUES (?,?,?,?,?,?)",
                    p.clienteId(), p.vence(), p.pontos(), canal, Sessao.id(), LocalDateTime.now());
        } catch (DbException e) {
            // outro computador marcou ao mesmo tempo: tudo bem
            if (Db.numero("SELECT COUNT(*) FROM avisos_vencimento WHERE cliente_id = ? AND vence_em = ?", p.clienteId(), p.vence()) == 0) throw e;
        }
    }

    // ------------------------------------------------------------------ envio automático (API oficial)

    /** Envia os avisos pendentes pela API oficial do WhatsApp. Chamado ao abrir o programa e no botão Atualizar. */
    public static ResultadoEnvio enviarAutomatico() {
        if (!ativo() || !modoApi() || !apiConfigurada()) return new ResultadoEnvio(0, 0, null);
        int ok = 0, falhas = 0;
        String erro = null;
        for (Pendente p : pendentes()) {
            try {
                enviarModelo(p);
                marcarAvisado(p, "API");
                ok++;
            } catch (Exception e) {
                falhas++;
                erro = e.getMessage();
                Atualizador.log("Aviso de vencimento falhou para cliente " + p.clienteId() + ": " + erro);
            }
        }
        return new ResultadoEnvio(ok, falhas, erro);
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    /** Modelo aprovado com 3 variáveis: {{1}} nome, {{2}} pontos, {{3}} data do vencimento. */
    static void enviarModelo(Pendente p) throws Exception {
        String tel = Formatos.digitos(p.telefone());
        if (!tel.startsWith("55")) tel = "55" + tel;
        JsonArray params = new JsonArray();
        for (String v : new String[]{Formatos.primeiroNome(p.nome()), Formatos.numero(p.pontos()), Formatos.data(p.vence())}) {
            JsonObject o = new JsonObject();
            o.addProperty("type", "text");
            o.addProperty("text", v);
            params.add(o);
        }
        JsonObject body = new JsonObject();
        body.addProperty("type", "body");
        body.add("parameters", params);
        JsonArray comps = new JsonArray();
        comps.add(body);
        JsonObject lang = new JsonObject();
        String idioma = Config.get(WA_IDIOMA);
        lang.addProperty("code", idioma.isBlank() ? "pt_BR" : idioma);
        JsonObject tpl = new JsonObject();
        tpl.addProperty("name", Config.get(WA_MODELO).trim());
        tpl.add("language", lang);
        tpl.add("components", comps);
        JsonObject msg = new JsonObject();
        msg.addProperty("messaging_product", "whatsapp");
        msg.addProperty("to", tel);
        msg.addProperty("type", "template");
        msg.add("template", tpl);

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://graph.facebook.com/v21.0/" + Config.get(WA_NUMERO_ID).trim() + "/messages"))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + Config.get(WA_TOKEN).trim())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(msg.toString()))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() / 100 != 2) {
            String detalhe = resp.body();
            try {
                detalhe = JsonParser.parseString(resp.body()).getAsJsonObject().getAsJsonObject("error").get("message").getAsString();
            } catch (Exception ignored) { }
            throw new Exception("WhatsApp recusou a mensagem (" + resp.statusCode() + "): " + detalhe);
        }
    }
}
