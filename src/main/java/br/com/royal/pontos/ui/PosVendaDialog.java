package br.com.royal.pontos.ui;

import br.com.royal.pontos.App;
import br.com.royal.pontos.model.Cliente;
import br.com.royal.pontos.service.ComprasCliente;
import br.com.royal.pontos.service.PosVenda;
import br.com.royal.pontos.util.Formatos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * Pós-venda pelo WhatsApp: mostra o que o cliente mais compra, gera a mensagem (Grok ou modelo pronto)
 * e abre a conversa do cliente com o texto já escrito.
 */
public final class PosVendaDialog {

    private PosVendaDialog() {}

    public static void abrir(Cliente c) {
        Dialog<ButtonType> d = new Dialog<>();
        d.setTitle("Pós-venda pelo WhatsApp");
        d.setHeaderText(c.nome() + "  ·  " + Formatos.telefone(c.telefone()));
        d.initOwner(App.janela());
        Ui.estilizar(d.getDialogPane());

        Label tituloProd = Ui.label("O que mais compra (últimos 12 meses)", "texto-forte");
        VBox produtos = new VBox(4, Ui.label("Buscando as compras no Bling...", "texto-suave"));

        TextArea msg = new TextArea();
        msg.setWrapText(true);
        msg.setPrefRowCount(9);
        msg.setPrefHeight(220);
        msg.setMinHeight(200);
        msg.setPromptText("Gerando a mensagem...");
        Label origem = Ui.label("", "texto-suave");
        origem.setWrapText(true);
        origem.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        origem.setMaxWidth(600);

        Button outra = Ui.botao(PosVenda.grokConfigurado() ? "Gerar outra com o Grok" : "Gerar de novo", "btn-secundario", Icones.SYNC);
        Button abrirWhats = Ui.botao("Abrir conversa no WhatsApp", "btn-verde", Icones.CHAT);
        abrirWhats.setDisable(true);
        outra.setDisable(true);

        final ComprasCliente.Resumo[] resumo = {null};
        Runnable gerar = () -> {
            outra.setDisable(true);
            abrirWhats.setDisable(true);
            msg.setText("");
            origem.setText(PosVenda.grokConfigurado() ? "O Grok está escrevendo a mensagem..." : "");
            Ui.async(() -> PosVenda.gerar(c, resumo[0]), m -> {
                msg.setText(m.texto());
                origem.setText(m.aviso() != null ? m.aviso()
                        : m.doGrok() ? "Mensagem escrita pelo Grok — revise e edite à vontade antes de enviar."
                        : "Mensagem padrão. Para mensagens personalizadas, configure o Grok em Configurações.");
                outra.setDisable(false);
                abrirWhats.setDisable(false);
            }, () -> { outra.setDisable(false); abrirWhats.setDisable(msg.getText().isBlank()); });
        };
        outra.setOnAction(e -> gerar.run());
        abrirWhats.setOnAction(e -> {
            if (msg.getText().isBlank()) return;
            Ui.abrirWhatsApp(c.telefone(), msg.getText());
        });

        HBox botoes = new HBox(10, outra, Ui.espaco(), abrirWhats);
        VBox box = new VBox(10, tituloProd, produtos, new Separator(), Ui.label("Mensagem", "texto-forte"), msg, origem, botoes);
        box.setPrefWidth(620);
        d.getDialogPane().setContent(box);
        d.getDialogPane().getButtonTypes().add(new ButtonType("Fechar", ButtonBar.ButtonData.CANCEL_CLOSE));

        Ui.async(() -> {
            String aviso = null;
            try { ComprasCliente.sincronizar(c); } catch (Exception ex) { aviso = ex.getMessage(); }
            return new Object[]{ComprasCliente.resumo(c.id()), aviso};
        }, r -> {
            resumo[0] = (ComprasCliente.Resumo) r[0];
            produtos.getChildren().clear();
            if (resumo[0].vazio()) {
                produtos.getChildren().add(Ui.label(r[1] != null ? "Não deu para ler as compras no Bling: " + r[1]
                        : "Ainda não há produtos deste cliente no Bling (vendas com o CPF dele).", "texto-suave"));
            } else {
                int i = 1;
                for (ComprasCliente.Produto p : resumo[0].maisComprados()) {
                    produtos.getChildren().add(Ui.label(i++ + ". " + p.nome() + "  —  " + p.vezes() + " compra(s), "
                            + ComprasCliente.quantidade(p.quantidade()) + " un., última em " + Formatos.data(p.ultima()), i == 2 ? "texto-forte" : "texto"));
                }
            }
            if (resumo[0].ultimaCompra() != null) {
                produtos.getChildren().add(Ui.label("Última compra: " + Formatos.data(resumo[0].ultimaCompra())
                        + "  ·  Saldo: " + Formatos.pontos(c.saldo()), "texto-suave"));
            }
            gerar.run();
        });
        d.showAndWait();
    }
}
