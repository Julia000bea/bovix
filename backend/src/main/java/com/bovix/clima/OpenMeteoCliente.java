package com.bovix.clima;

import com.bovix.calculo.Itu;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Cliente das APIs gratuitas do Open-Meteo (open-meteo.com), usadas quando a fazenda não tem
 * estação do INMET com token: não precisam de chave e cobrem qualquer latitude/longitude.
 *
 * - Previsão (api.open-meteo.com/v1/forecast): 7 dias, hora a hora, e os últimos dias já passados.
 * - Histórico (archive-api.open-meteo.com/v1/archive): de 1940 até ~5 dias atrás.
 * - Geocodificação (geocoding-api.open-meteo.com/v1/search): cidade + UF → latitude/longitude.
 *
 * Uso gratuito só para fins não comerciais, com atribuição (dados CC BY 4.0). Sem dependência do
 * Spring, para poder ser testado isoladamente.
 */
public class OpenMeteoCliente {

    /** Abaixo disso o histórico (reanálise) ainda não tem o dia: usa a API de previsão. */
    static final int ATRASO_HISTORICO_DIAS = 6;

    public record Coordenadas(double latitude, double longitude, String nome) {}

    public record Atual(LocalDateTime horario, Double temperatura, Double umidade, Double itu, String nivel) {}

    /** Um dia da previsão. ITU calculado hora a hora; horaItuMax = hora local do pico (0 a 23). */
    public record DiaPrevisao(LocalDate data, Double tempMax, Double tempMin, Double umidadeMedia,
                              Double chuvaMm, Integer chuvaProbabilidade, Integer codigoTempo,
                              Double ituMedio, Double ituMax, Integer horaItuMax, Integer horasItuAcima72,
                              String nivel) {}

    public record Previsao(Atual atual, List<DiaPrevisao> dias) {}

    private final String urlPrevisao;
    private final String urlHistorico;
    private final String urlGeocodificacao;
    private final Duration timeout;
    private final HttpClient http;
    private static final ObjectMapper JSON = new ObjectMapper();

    public OpenMeteoCliente(String urlPrevisao, String urlHistorico, String urlGeocodificacao, int timeoutSegundos) {
        this.urlPrevisao = semBarraFinal(urlPrevisao);
        this.urlHistorico = semBarraFinal(urlHistorico);
        this.urlGeocodificacao = semBarraFinal(urlGeocodificacao);
        this.timeout = Duration.ofSeconds(timeoutSegundos);
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    // ------------------------------------------------------------------ histórico (hora a hora)

    /**
     * Leituras horárias (instante em UTC) que cobrem os dias locais de inicio a fim. Dias antigos
     * vêm do histórico; os mais recentes (que o histórico ainda não tem), da API de previsão.
     */
    public List<LeituraHoraria> leituras(double lat, double lon, LocalDate inicio, LocalDate fim, LocalDate hoje)
            throws FonteClimaException {
        // as horas vêm em UTC: o fim do dia local (Brasil, UTC-3) cai no dia seguinte em UTC
        LocalDate fimUtc = fim.plusDays(1);
        LocalDate corte = hoje.minusDays(ATRASO_HISTORICO_DIAS);
        List<LeituraHoraria> leituras = new ArrayList<>();

        if (inicio.isBefore(corte)) {
            LocalDate ate = fimUtc.isBefore(corte) ? fimUtc : corte.minusDays(1);
            leituras.addAll(lerHorario(get(urlHistorico + "/v1/archive?" + coordenadas(lat, lon)
                    + "&start_date=" + inicio + "&end_date=" + ate
                    + "&hourly=temperature_2m,relative_humidity_2m&timezone=GMT")));
        }
        if (!fimUtc.isBefore(corte)) {
            LocalDate de = inicio.isAfter(corte) ? inicio : corte;
            LocalDate ate = fimUtc.isAfter(hoje.plusDays(1)) ? hoje.plusDays(1) : fimUtc;
            leituras.addAll(lerHorario(get(urlPrevisao + "/v1/forecast?" + coordenadas(lat, lon)
                    + "&start_date=" + de + "&end_date=" + ate
                    + "&hourly=temperature_2m,relative_humidity_2m&timezone=GMT")));
        }
        return leituras;
    }

    /** Resposta horária com timezone=GMT: "time" sem fuso, em UTC. */
    static List<LeituraHoraria> lerHorario(String corpo) throws FonteClimaException {
        JsonNode hourly = raiz(corpo).path("hourly");
        JsonNode tempos = hourly.path("time");
        JsonNode temps = hourly.path("temperature_2m");
        JsonNode urs = hourly.path("relative_humidity_2m");
        List<LeituraHoraria> leituras = new ArrayList<>();
        for (int i = 0; i < tempos.size(); i++) {
            try {
                LocalDateTime t = LocalDateTime.parse(tempos.get(i).asText());
                leituras.add(new LeituraHoraria(t.toInstant(ZoneOffset.UTC), numero(temps.get(i)), numero(urs.get(i)), null, null));
            } catch (RuntimeException ignorada) {
                // hora com formato inválido: ignora só ela
            }
        }
        return leituras;
    }

    // ------------------------------------------------------------------ previsão (7 dias)

    public Previsao previsao(double lat, double lon, ZoneId zona) throws FonteClimaException {
        String fuso = URLEncoder.encode(zona.getId(), StandardCharsets.UTF_8);
        return lerPrevisao(get(urlPrevisao + "/v1/forecast?" + coordenadas(lat, lon)
                + "&current=temperature_2m,relative_humidity_2m"
                + "&hourly=temperature_2m,relative_humidity_2m"
                + "&daily=temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,weather_code"
                + "&forecast_days=7&timezone=" + fuso));
    }

    /** Resposta da previsão com timezone local: horários sem fuso, já na hora da fazenda. */
    static Previsao lerPrevisao(String corpo) throws FonteClimaException {
        JsonNode raiz = raiz(corpo);

        // ITU hora a hora, agrupado por dia local
        Map<LocalDate, List<double[]>> horasPorDia = new TreeMap<>();
        JsonNode hourly = raiz.path("hourly");
        for (int i = 0; i < hourly.path("time").size(); i++) {
            try {
                LocalDateTime t = LocalDateTime.parse(hourly.path("time").get(i).asText());
                Double temp = numero(hourly.path("temperature_2m").get(i));
                Double ur = numero(hourly.path("relative_humidity_2m").get(i));
                if (temp == null || ur == null) continue;
                horasPorDia.computeIfAbsent(t.toLocalDate(), d -> new ArrayList<>())
                        .add(new double[]{t.getHour(), temp, ur, Itu.calcular(temp, ur)});
            } catch (RuntimeException ignorada) {
                // hora inválida
            }
        }

        JsonNode daily = raiz.path("daily");
        List<DiaPrevisao> dias = new ArrayList<>();
        for (int i = 0; i < daily.path("time").size(); i++) {
            LocalDate data;
            try {
                data = LocalDate.parse(daily.path("time").get(i).asText());
            } catch (RuntimeException e) {
                continue;
            }
            List<double[]> horas = horasPorDia.getOrDefault(data, List.of());
            Double ituMax = null, ituMedio = null, urMedia = null;
            Integer horaMax = null, acima = null;
            if (!horas.isEmpty()) {
                double soma = 0, somaUr = 0, max = Double.NEGATIVE_INFINITY;
                int n = 0, horaDoMax = 0;
                for (double[] h : horas) {
                    soma += h[3];
                    somaUr += h[2];
                    if (h[3] > max) {
                        max = h[3];
                        horaDoMax = (int) h[0];
                    }
                    if (h[3] > Itu.LIMIAR_ESTRESSE) n++;
                }
                ituMax = AgregadorClima.r(max);
                ituMedio = AgregadorClima.r(soma / horas.size());
                urMedia = AgregadorClima.r(somaUr / horas.size());
                horaMax = horaDoMax;
                acima = n;
            }
            Double chuvaProb = numero(daily.path("precipitation_probability_max").get(i));
            Double codigo = numero(daily.path("weather_code").get(i));
            dias.add(new DiaPrevisao(data,
                    AgregadorClima.r(numero(daily.path("temperature_2m_max").get(i))),
                    AgregadorClima.r(numero(daily.path("temperature_2m_min").get(i))),
                    urMedia,
                    AgregadorClima.r(numero(daily.path("precipitation_sum").get(i))),
                    chuvaProb == null ? null : (int) Math.round(chuvaProb),
                    codigo == null ? null : (int) Math.round(codigo),
                    ituMedio, ituMax, horaMax, acima,
                    ituMax == null ? null : Itu.nivel(ituMax)));
        }

        Atual atual = null;
        JsonNode cur = raiz.path("current");
        if (!cur.isMissingNode()) {
            Double temp = numero(cur.get("temperature_2m"));
            Double ur = numero(cur.get("relative_humidity_2m"));
            Double itu = temp != null && ur != null ? AgregadorClima.r(Itu.calcular(temp, ur)) : null;
            LocalDateTime horario = null;
            try {
                horario = LocalDateTime.parse(cur.path("time").asText());
            } catch (RuntimeException ignorada) {
                // sem horário
            }
            atual = new Atual(horario, temp, ur, itu, itu == null ? null : Itu.nivel(itu));
        }
        return new Previsao(atual, dias);
    }

    // ------------------------------------------------------------------ geocodificação

    /** Latitude/longitude da cidade no estado (UF). Vazio se não achar. */
    public Optional<Coordenadas> geocodificar(String cidade, String uf) throws FonteClimaException {
        if (cidade == null || cidade.isBlank()) return Optional.empty();
        String nome = URLEncoder.encode(cidade.trim(), StandardCharsets.UTF_8);
        return lerGeocodificacao(get(urlGeocodificacao + "/v1/search?name=" + nome
                + "&count=10&language=pt&format=json&countryCode=BR"), uf);
    }

    /** Escolhe o resultado do estado informado; sem UF (ou sem resultado no estado), o primeiro. */
    static Optional<Coordenadas> lerGeocodificacao(String corpo, String uf) throws FonteClimaException {
        JsonNode resultados = raiz(corpo).path("results");
        if (!resultados.isArray() || resultados.isEmpty()) return Optional.empty();
        String estado = uf == null ? null : ESTADOS.get(uf.trim().toUpperCase(Locale.ROOT));
        JsonNode escolhido = resultados.get(0);
        if (estado != null) {
            for (JsonNode r : resultados) {
                if (normalizar(r.path("admin1").asText()).equals(normalizar(estado))) {
                    escolhido = r;
                    break;
                }
            }
        }
        if (!escolhido.hasNonNull("latitude") || !escolhido.hasNonNull("longitude")) return Optional.empty();
        String admin = escolhido.path("admin1").asText("");
        String rotulo = escolhido.path("name").asText("") + (admin.isEmpty() ? "" : " (" + admin + ")");
        return Optional.of(new Coordenadas(escolhido.get("latitude").asDouble(), escolhido.get("longitude").asDouble(), rotulo));
    }

    // ------------------------------------------------------------------ utilitários

    private String get(String url) throws FonteClimaException {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                    .header("Accept", "application/json").GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() != 200) {
                String motivo = "";
                try {
                    motivo = JSON.readTree(res.body()).path("reason").asText("");
                } catch (Exception ignorada) {
                    // corpo sem JSON
                }
                throw new FonteClimaException("Open-Meteo respondeu " + res.statusCode() + (motivo.isEmpty() ? "" : ": " + motivo));
            }
            return res.body();
        } catch (FonteClimaException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FonteClimaException("Consulta ao Open-Meteo interrompida.");
        } catch (Exception e) {
            throw new FonteClimaException("Open-Meteo indisponível: " + e.getClass().getSimpleName());
        }
    }

    private static JsonNode raiz(String corpo) throws FonteClimaException {
        try {
            JsonNode r = JSON.readTree(corpo == null ? "" : corpo);
            if (r == null || !r.isObject()) throw new FonteClimaException("Resposta do Open-Meteo em formato inesperado.");
            if (r.path("error").asBoolean(false)) {
                throw new FonteClimaException("Open-Meteo: " + r.path("reason").asText("erro"));
            }
            return r;
        } catch (FonteClimaException e) {
            throw e;
        } catch (Exception e) {
            throw new FonteClimaException("Resposta do Open-Meteo em formato inesperado.");
        }
    }

    private static String coordenadas(double lat, double lon) {
        return String.format(Locale.ROOT, "latitude=%.4f&longitude=%.4f", lat, lon);
    }

    private static Double numero(JsonNode n) {
        if (n == null || n.isNull() || !n.isNumber()) return null;
        double v = n.asDouble();
        return Double.isNaN(v) ? null : v;
    }

    private static String semBarraFinal(String url) {
        return url == null ? "" : url.replaceAll("/+$", "");
    }

    private static String normalizar(String s) {
        return Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).trim();
    }

    private static final Map<String, String> ESTADOS = Map.ofEntries(
            Map.entry("AC", "Acre"), Map.entry("AL", "Alagoas"), Map.entry("AP", "Amapá"), Map.entry("AM", "Amazonas"),
            Map.entry("BA", "Bahia"), Map.entry("CE", "Ceará"), Map.entry("DF", "Distrito Federal"),
            Map.entry("ES", "Espírito Santo"), Map.entry("GO", "Goiás"), Map.entry("MA", "Maranhão"),
            Map.entry("MT", "Mato Grosso"), Map.entry("MS", "Mato Grosso do Sul"), Map.entry("MG", "Minas Gerais"),
            Map.entry("PA", "Pará"), Map.entry("PB", "Paraíba"), Map.entry("PR", "Paraná"), Map.entry("PE", "Pernambuco"),
            Map.entry("PI", "Piauí"), Map.entry("RJ", "Rio de Janeiro"), Map.entry("RN", "Rio Grande do Norte"),
            Map.entry("RS", "Rio Grande do Sul"), Map.entry("RO", "Rondônia"), Map.entry("RR", "Roraima"),
            Map.entry("SC", "Santa Catarina"), Map.entry("SP", "São Paulo"), Map.entry("SE", "Sergipe"),
            Map.entry("TO", "Tocantins"));
}
