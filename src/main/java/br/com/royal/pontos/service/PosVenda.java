package br.com.royal.pontos.service;

import br.com.royal.pontos.model.Cliente;
import br.com.royal.pontos.util.Formatos;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Mensagem de pós-venda pelo WhatsApp, em cima do que o cliente mais compra — escrita pelo Grok (xAI) ou por um modelo pronto. */
public final class PosVenda {

    public static final String GROK_CHAVE = "grok_api_key";
    public static final String GROK_MODELO = "grok_modelo";
    public static final String MODELO_PADRAO = "grok-4.7";

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    private PosVenda() {}

    public static boolean grokConfigurado() { return !Config.get(GROK_CHAVE).isBlank(); }

    public record Mensagem(String texto, boolean doGrok, String aviso) {}

    public static Mensagem gerar(Cliente c, ComprasCliente.Resumo r) {
        if (grokConfigurado()) {
            try {
                return new Mensagem(grok(c, r), true, null);
            } catch (Exception e) {
                Atualizador.log("Grok falhou: " + e.getMessage());
                return new Mensagem(modelo(c, r), false, "Grok indisponível (" + e.getMessage() + "). Usei a mensagem padrão.");
            }
        }
        return new Mensagem(modelo(c, r), false, null);
    }

    /** Mensagem pronta, sem inteligência artificial. */
    public static String modelo(Cliente c, ComprasCliente.Resumo r) {
        String nome = Formatos.primeiroNome(c.nome());
        StringBuilder sb = new StringBuilder("Olá, ").append(nome).append("! Tudo bem? Aqui é da Royal Parafusos e EPIs. 😊\n\n");
        if (!r.vazio()) {
            String prod = r.maisComprados().get(0).nome();
            sb.append("Passando para saber se deu tudo certo com a sua compra de ").append(minusculo(prod))
                    .append(". Se precisar repor ou de qualquer outra coisa, é só chamar aqui que já separamos para você.");
        } else {
            sb.append("Passando para agradecer pela preferência e saber se deu tudo certo com a sua última compra. "
                    + "Se precisar de algo, é só chamar aqui.");
        }
        if (c.saldo() > 0) sb.append("\n\nVocê tem ").append(Formatos.pontos(c.saldo())).append(" no Royal Pontos para trocar por prêmios.");
        sb.append("\n\nRoyal Parafusos e EPIs — Da OBRA ao AGRO.");
        return sb.toString();
    }

    private static String minusculo(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.trim();
        return t.equals(t.toUpperCase()) ? t.toLowerCase() : t;
    }

    private static String grok(Cliente c, ComprasCliente.Resumo r) throws Exception {
        StringBuilder dados = new StringBuilder();
        dados.append("Primeiro nome do cliente: ").append(Formatos.primeiroNome(c.nome())).append('\n');
        if (r.ultimaCompra() != null) {
            long dias = ChronoUnit.DAYS.between(r.ultimaCompra(), LocalDate.now());
            dados.append("Última compra: ").append(Formatos.data(r.ultimaCompra())).append(" (há ").append(dias).append(" dias)\n");
        }
        if (r.vazio()) {
            dados.append("Produtos comprados: não temos o detalhe dos produtos deste cliente.\n");
        } else {
            dados.append("Produtos que mais compra nos últimos 12 meses (do mais frequente para o menos):\n");
            for (ComprasCliente.Produto p : r.maisComprados()) {
                dados.append("- ").append(p.nome()).append(": comprou em ").append(p.vezes()).append(" pedido(s), ")
                        .append(ComprasCliente.quantidade(p.quantidade())).append(" unidade(s) no total, última vez em ")
                        .append(p.ultima() == null ? "?" : Formatos.data(p.ultima())).append('\n');
            }
        }
        dados.append("Saldo no programa de pontos Royal Pontos: ").append(Formatos.numero(c.saldo())).append(" pontos\n");

        String sistema = """
                Você escreve mensagens de WhatsApp de pós-venda para a Royal Parafusos e EPIs, loja de parafusos, ferramentas, \
                EPIs e produtos para obra e agro em Salinas/MG (slogan: "Da OBRA ao AGRO.").
                Regras:
                - Português do Brasil, tom cordial e próximo, como um vendedor de loja do interior de Minas que conhece o cliente. Sem exageros.
                - Foque no produto que o cliente mais compra: pergunte se deu tudo certo com ele e ofereça ajuda para repor \
                (se já faz um tempo da última compra) ou indique algo que combine com ele (ex.: EPI, acessório, consumível do mesmo uso), sem inventar marca.
                - NÃO invente preços, promoções, descontos, prazos, estoque ou entregas.
                - Se o saldo de pontos for maior que zero, lembre em uma frase curta que ele tem pontos no Royal Pontos para trocar por prêmios.
                - No máximo 500 caracteres, 2 parágrafos curtos, no máximo 2 emojis, sem hashtags, sem links.
                - Escreva o nome do produto de forma natural (não em caixa alta, sem códigos).
                - Termine com: "Royal Parafusos e EPIs".
                - Responda SOMENTE com o texto da mensagem, sem aspas e sem explicações.""";

        JsonArray msgs = new JsonArray();
        JsonObject s = new JsonObject();
        s.addProperty("role", "system");
        s.addProperty("content", sistema);
        msgs.add(s);
        JsonObject u = new JsonObject();
        u.addProperty("role", "user");
        u.addProperty("content", "Escreva a mensagem de pós-venda com base nestes dados:\n" + dados);
        msgs.add(u);
        JsonObject body = new JsonObject();
        String modelo = Config.get(GROK_MODELO);
        body.addProperty("model", modelo.isBlank() ? MODELO_PADRAO : modelo.trim());
        body.add("messages", msgs);
        body.addProperty("temperature", 0.8);
        body.addProperty("max_tokens", 600);

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.x.ai/v1/chat/completions"))
                .timeout(Duration.ofSeconds(90))
                .header("Authorization", "Bearer " + Config.get(GROK_CHAVE).trim())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() / 100 != 2) {
            String det = resp.body();
            try {
                JsonObject j = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (j.has("error")) det = j.get("error").isJsonObject() ? j.getAsJsonObject("error").get("message").getAsString() : j.get("error").getAsString();
            } catch (Exception ignored) { }
            if (resp.statusCode() == 401 || resp.statusCode() == 403) det = "chave do Grok inválida ou sem créditos";
            throw new Exception(det.length() > 160 ? det.substring(0, 160) + "…" : det);
        }
        JsonObject j = JsonParser.parseString(resp.body()).getAsJsonObject();
        String txt = j.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message").get("content").getAsString().trim();
        if (txt.startsWith("\"") && txt.endsWith("\"") && txt.length() > 2) txt = txt.substring(1, txt.length() - 1).trim();
        if (txt.isBlank()) throw new Exception("o Grok não devolveu texto");
        return txt;
    }

    /** Teste rápido da chave (botão "Testar" nas Configurações). */
    public static String testar() throws Exception {
        Cliente fake = new Cliente(0, "Maria Teste", "", "", "", null, true, true, null, 120);
        ComprasCliente.Resumo r = new ComprasCliente.Resumo(java.util.List.of(
                new ComprasCliente.Produto("Luva de vaqueta", 3, new java.math.BigDecimal("6"), LocalDate.now().minusDays(40))),
                LocalDate.now().minusDays(40), 3);
        return grok(fake, r);
    }
}
