package br.com.royal.pontos.service;

import br.com.royal.pontos.db.Db;
import br.com.royal.pontos.model.Cliente;
import br.com.royal.pontos.util.Formatos;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Histórico de produtos que cada cliente compra, lido dos pedidos de venda do Bling (itens de cada pedido).
 * Fica guardado na tabela compras_itens para o pós-venda ("o que esse cliente mais compra?").
 */
public final class ComprasCliente {

    private ComprasCliente() {}

    public record Produto(String nome, int vezes, BigDecimal quantidade, LocalDate ultima) {}

    public record Resumo(List<Produto> maisComprados, LocalDate ultimaCompra, int pedidos) {
        public boolean vazio() { return maisComprados.isEmpty(); }
    }

    /** Guarda os itens de um pedido do Bling (se ainda não estiverem guardados). Retorna true se gravou. */
    public static boolean salvarPedido(long clienteId, String idPedido) {
        if (idPedido == null || idPedido.isBlank()) return false;
        if (Db.numero("SELECT COUNT(*) FROM compras_itens WHERE bling_pedido_id = ?", idPedido) > 0) return false;
        JsonObject r = BlingService.api("pedidos/vendas/" + idPedido);
        JsonObject p = r.has("data") && r.get("data").isJsonObject() ? r.getAsJsonObject("data") : new JsonObject();
        LocalDate data = BlingService.dataDe(p, "data");
        JsonArray itens = p.has("itens") && p.get("itens").isJsonArray() ? p.getAsJsonArray("itens") : new JsonArray();
        int seq = 0;
        for (JsonElement el : itens) {
            JsonObject it = el.getAsJsonObject();
            String desc = BlingService.texto(it, "descricao");
            if (desc.isBlank() && it.has("produto") && it.get("produto").isJsonObject()) desc = BlingService.texto(it.getAsJsonObject("produto"), "nome");
            if (desc.isBlank()) continue;
            seq++;
            try {
                Db.executar("INSERT INTO compras_itens(cliente_id, bling_pedido_id, item, data, codigo, produto, quantidade, valor) VALUES (?,?,?,?,?,?,?,?)",
                        clienteId, idPedido, seq, data, BlingService.texto(it, "codigo"), desc.trim(),
                        BlingService.decimal(it, "quantidade"), BlingService.decimal(it, "valor"));
            } catch (br.com.royal.pontos.db.DbException dup) {
                return false; // outro computador gravou ao mesmo tempo
            }
        }
        if (seq == 0) {
            // pedido sem itens: marca para não buscar de novo
            try {
                Db.executar("INSERT INTO compras_itens(cliente_id, bling_pedido_id, item, data, codigo, produto, quantidade, valor) VALUES (?,?,0,?,'','',0,0)",
                        clienteId, idPedido, data);
            } catch (br.com.royal.pontos.db.DbException ignored) { }
        }
        return seq > 0;
    }

    /**
     * Busca no Bling os pedidos deste cliente (pelo CPF) dos últimos 12 meses e guarda os produtos.
     * Só baixa pedidos que ainda não estão guardados (no máximo 25 por vez, para ser rápido).
     */
    public static int sincronizar(Cliente c) {
        if (!BlingService.conectado()) return 0;
        String idContato = BlingService.contatoPorCpf(c.cpf());
        if (idContato == null) return 0;
        LocalDate inicio = LocalDate.now().minusDays(365);
        int novos = 0;
        for (int pagina = 1; pagina <= 3 && novos < 25; pagina++) {
            JsonObject r = BlingService.api("pedidos/vendas?pagina=" + pagina + "&limite=100&idContato=" + idContato
                    + "&dataInicial=" + inicio + "&dataFinal=" + LocalDate.now());
            JsonArray dados = r.has("data") && r.get("data").isJsonArray() ? r.getAsJsonArray("data") : new JsonArray();
            for (JsonElement el : dados) {
                if (novos >= 25) break;
                String id = BlingService.texto(el.getAsJsonObject(), "id");
                if (salvarPedido(c.id(), id)) novos++;
            }
            if (dados.size() < 100) break;
        }
        return novos;
    }

    public static Resumo resumo(long clienteId) {
        LocalDate desde = LocalDate.now().minusDays(365);
        List<Produto> top = Db.lista("""
                SELECT produto, COUNT(DISTINCT bling_pedido_id) AS vezes, SUM(quantidade) AS qtd, MAX(data) AS ultima
                  FROM compras_itens
                 WHERE cliente_id = ? AND item > 0 AND data >= ?
                 GROUP BY produto
                 ORDER BY COUNT(DISTINCT bling_pedido_id) DESC, SUM(quantidade) DESC, MAX(data) DESC
                 LIMIT 5""",
                rs -> new Produto(rs.getString(1), rs.getInt(2), rs.getBigDecimal(3), rs.getObject(4, LocalDate.class)),
                clienteId, desde);
        LocalDate ultima = Db.um("SELECT MAX(criado_em) FROM movimentos WHERE cliente_id = ? AND tipo = 'COMPRA'",
                rs -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toLocalDateTime().toLocalDate(), clienteId);
        LocalDate ultimaItens = top.stream().map(Produto::ultima).filter(java.util.Objects::nonNull).max(LocalDate::compareTo).orElse(null);
        if (ultima == null || (ultimaItens != null && ultimaItens.isAfter(ultima))) ultima = ultimaItens;
        long pedidos = Db.numero("SELECT COUNT(DISTINCT bling_pedido_id) FROM compras_itens WHERE cliente_id = ? AND data >= ?", clienteId, desde);
        return new Resumo(top, ultima, (int) pedidos);
    }

    public static String quantidade(BigDecimal q) {
        if (q == null) return "";
        return q.stripTrailingZeros().scale() <= 0 ? q.toBigInteger().toString() : q.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }
}
