package com.bovix.service;

import com.bovix.dto.AlertaDoDia;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;
    private final Clock clock;

    @Value("${bovix.notificacao.remetente}")
    private String remetente;

    public void enviarQuadroDoDia(String destino, String nomeFazenda, List<AlertaDoDia> alertas) {
        SimpleMailMessage mensagem = new SimpleMailMessage();
        mensagem.setFrom(remetente);
        mensagem.setTo(destino);
        mensagem.setSubject("Bovix — Quadro do dia (" + nomeFazenda + ") — "
                + LocalDate.now(clock).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));
        mensagem.setText(montarCorpo(nomeFazenda, alertas));
        mailSender.send(mensagem);
    }

    public void enviarRedefinicaoSenha(String destino, String nome, String link) {
        SimpleMailMessage mensagem = new SimpleMailMessage();
        mensagem.setFrom(remetente);
        mensagem.setTo(destino);
        mensagem.setSubject("Bovix — Redefinição de senha");
        mensagem.setText("Olá" + (nome != null && !nome.isBlank() ? ", " + nome : "") + "!\n\n"
                + "Recebemos um pedido para redefinir a senha da sua conta no Bovix.\n"
                + "Para criar uma nova senha, abra o link abaixo (vale por 1 hora e só pode ser usado uma vez):\n\n"
                + link + "\n\n"
                + "Se não foi você, ignore este e-mail: sua senha continua a mesma.\n\n"
                + "--\nEnviado automaticamente pelo Bovix.");
        mailSender.send(mensagem);
    }

    private String montarCorpo(String nomeFazenda, List<AlertaDoDia> alertas) {
        StringBuilder sb = new StringBuilder();
        sb.append("Bom dia! Aqui está o quadro do dia da ").append(nomeFazenda).append(":\n\n");

        if (alertas.isEmpty()) {
            sb.append("Nenhum alerta de reprodução, carência, vacina ou estresse térmico para os próximos dias.\n");
        } else {
            for (AlertaDoDia a : alertas) {
                sb.append("- [").append(rotuloUrgencia(a.getUrgencia())).append("] ");
                if (a.getAnimalBrinco() == null) {
                    // alerta da fazenda (ex.: estresse térmico), sem animal
                    sb.append(a.getTexto()).append("\n");
                    continue;
                }
                sb.append("#").append(a.getAnimalBrinco());
                if (a.getAnimalNome() != null && !a.getAnimalNome().isBlank()) {
                    sb.append(" (").append(a.getAnimalNome()).append(")");
                }
                sb.append(" - ").append(a.getTexto()).append("\n");
            }
        }

        if (alertas.stream().anyMatch(a -> "clima".equals(a.getTipo()))) {
            sb.append("\nPrevisão do tempo: Open-Meteo.com (CC BY 4.0).\n");
        }
        sb.append("\n--\nEnviado automaticamente pelo Bovix. Para ajustar o horário ou desligar esse ")
          .append("e-mail, acesse Configurações dentro do sistema.");
        return sb.toString();
    }

    private String rotuloUrgencia(String urgencia) {
        if (urgencia == null) return "PRÓXIMO";
        return switch (urgencia) {
            case "atrasado" -> "ATRASADO";
            case "urgente" -> "URGENTE";
            case "ativo" -> "EM ANDAMENTO";
            default -> "PRÓXIMO";
        };
    }
}
