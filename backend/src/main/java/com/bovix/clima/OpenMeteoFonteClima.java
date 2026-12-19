package com.bovix.clima;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Clima diário pelo Open-Meteo, para fazendas sem estação do INMET: usa a latitude/longitude da
 * fazenda. No banco (clima_diario), a "estação" é uma chave com as coordenadas arredondadas,
 * por exemplo "om:-27.10:-52.62" — fazendas vizinhas (mesmo ponto de ~1 km) compartilham os dados.
 */
@Component
public class OpenMeteoFonteClima implements FonteClima {

    public static final String PREFIXO = "om:";

    private final OpenMeteoCliente cliente;
    private final Clock clock;
    private final ZoneId zona;

    @Autowired
    public OpenMeteoFonteClima(@Value("${bovix.open-meteo.url-previsao:https://api.open-meteo.com}") String urlPrevisao,
                               @Value("${bovix.open-meteo.url-historico:https://archive-api.open-meteo.com}") String urlHistorico,
                               @Value("${bovix.open-meteo.url-geocodificacao:https://geocoding-api.open-meteo.com}") String urlGeo,
                               @Value("${bovix.open-meteo.timeout-segundos:15}") int timeoutSegundos,
                               Clock clock) {
        this(new OpenMeteoCliente(urlPrevisao, urlHistorico, urlGeo, timeoutSegundos), clock);
    }

    public OpenMeteoFonteClima(OpenMeteoCliente cliente, Clock clock) {
        this.cliente = cliente;
        this.clock = clock;
        this.zona = clock.getZone();
    }

    @Override
    public String nome() {
        return "open-meteo";
    }

    /** Chave usada como "estação" no banco para estas coordenadas (2 casas decimais ≈ 1 km). */
    public static String chave(double latitude, double longitude) {
        return String.format(Locale.ROOT, "%s%.2f:%.2f", PREFIXO, latitude, longitude);
    }

    public static boolean ehChave(String estacao) {
        return estacao != null && estacao.startsWith(PREFIXO);
    }

    /** Coordenadas de uma chave "om:lat:lon". */
    static double[] coordenadas(String chave) throws FonteClimaException {
        if (!ehChave(chave)) throw new FonteClimaException("Chave de clima inválida: " + chave);
        String[] partes = chave.substring(PREFIXO.length()).split(":");
        try {
            return new double[]{Double.parseDouble(partes[0]), Double.parseDouble(partes[1])};
        } catch (RuntimeException e) {
            throw new FonteClimaException("Chave de clima inválida: " + chave);
        }
    }

    @Override
    public List<ClimaDiario> buscar(String estacao, LocalDate inicio, LocalDate fim) throws FonteClimaException {
        double[] c = coordenadas(estacao);
        LocalDate hoje = LocalDate.now(clock);
        List<LeituraHoraria> leituras = cliente.leituras(c[0], c[1], inicio, fim, hoje);
        return AgregadorClima.agregar(leituras, estacao, nome(), zona).stream()
                .filter(d -> !d.data().isBefore(inicio) && !d.data().isAfter(fim))
                .toList();
    }

    public OpenMeteoCliente.Previsao previsao(double latitude, double longitude) throws FonteClimaException {
        return cliente.previsao(latitude, longitude, zona);
    }

    public Optional<OpenMeteoCliente.Coordenadas> geocodificar(String cidade, String uf) throws FonteClimaException {
        return cliente.geocodificar(cidade, uf);
    }
}
