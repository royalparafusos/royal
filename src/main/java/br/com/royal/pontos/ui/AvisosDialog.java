package br.com.royal.pontos.ui;

import br.com.royal.pontos.App;
import br.com.royal.pontos.service.AvisoVencimento;
import br.com.royal.pontos.util.Formatos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.List;

/** Lista de clientes que precisam ser avisados do vencimento dos pontos, com envio pelo WhatsApp. */
public final class AvisosDialog {

    private AvisosDialog() {}

    public static void abrir(Runnable aoFechar) {
        Dialog<ButtonType> d = new Dialog<>();
        d.setTitle("Avisos de vencimento");
        d.setHeaderText("Clientes com pontos vencendo nos próximos " + AvisoVencimento.dias() + " dias");
        d.initOwner(App.janela());
        Ui.estilizar(d.getDialogPane());

        VBox lista = new VBox(8);
        Label vazio = Ui.label("Carregando...", "texto-suave");
        lista.getChildren().add(vazio);
        ScrollPane rol = new ScrollPane(lista);
        rol.setFitToWidth(true);
        rol.setPrefSize(720, 440);

        Label dica = Ui.label("\"Enviar no WhatsApp\" abre a conversa com a mensagem pronta — é só apertar enviar. "
                + "Cada cliente é avisado uma vez por vencimento.", "texto-suave");
        dica.setWrapText(true);
        d.getDialogPane().setContent(new VBox(12, dica, rol));
        d.getDialogPane().getButtonTypes().add(new ButtonType("Fechar", ButtonBar.ButtonData.CANCEL_CLOSE));

        Ui.async(AvisoVencimento::pendentes, pend -> preencher(lista, pend));
        d.showAndWait();
        if (aoFechar != null) aoFechar.run();
    }

    private static void preencher(VBox lista, List<AvisoVencimento.Pendente> pend) {
        lista.getChildren().clear();
        if (pend.isEmpty()) {
            lista.getChildren().add(Ui.label("Nenhum cliente para avisar agora. 👍", "texto-suave"));
            return;
        }
        for (AvisoVencimento.Pendente p : pend) {
            Label nome = Ui.nome(p.nome(), "texto-forte", 320);
            Label info = Ui.label(Formatos.telefone(p.telefone()) + "  ·  " + Formatos.pontos(p.pontos())
                    + " vencem em " + Formatos.data(p.vence()), "texto-suave");
            VBox txt = new VBox(2, nome, info);
            Button enviar = Ui.botao("Enviar no WhatsApp", "btn-verde", Icones.CHAT);
            Button marcar = Ui.botao("Já avisei", "btn-secundario", Icones.CHECK);
            HBox linha = new HBox(12, txt, Ui.espaco(), enviar, marcar);
            linha.setAlignment(Pos.CENTER_LEFT);
            linha.setPadding(new Insets(10, 12, 10, 12));
            linha.getStyleClass().add("card");
            Runnable concluir = () -> {
                enviar.setDisable(true);
                marcar.setDisable(true);
                info.setText("✔ Avisado  ·  " + info.getText());
                linha.setOpacity(0.55);
            };
            enviar.setOnAction(e -> {
                Ui.abrirWhatsApp(p.telefone(), AvisoVencimento.mensagem(p));
                if (Ui.tentar(() -> AvisoVencimento.marcarAvisado(p, "MANUAL"))) concluir.run();
            });
            marcar.setOnAction(e -> {
                if (Ui.tentar(() -> AvisoVencimento.marcarAvisado(p, "MANUAL"))) concluir.run();
            });
            lista.getChildren().add(linha);
        }
    }
}
