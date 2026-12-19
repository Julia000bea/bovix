package com.bovix.service;

import com.bovix.clima.ClimaDiario;
import com.bovix.clima.CsvFonteClima;
import com.bovix.clima.FonteClimaException;
import com.bovix.clima.OpenMeteoCliente;
import com.bovix.clima.OpenMeteoFonteClima;
import com.bovix.dto.LocalizacaoRequest;
import com.bovix.model.Fazenda;
import com.bovix.repository.ClimaRepository;
import com.bovix.repository.FazendaRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Clima da fazenda: série por período, previsão, importação de CSV e localização/estação.
 *
 * De onde vem o clima:
 * - fazenda com estação do INMET: dados da estação (busca automática com token, ou CSV importado);
 * - sem estação: Open-Meteo pela latitude/longitude da fazenda. Sem coordenadas cadastradas, elas
 *   são buscadas pela cidade/UF da fazenda (e gravadas). O histórico do Open-Meteo é baixado na
 *   primeira consulta de cada período e fica guardado em clima_diario.
 * A previsão dos próximos 7 dias vem sempre do Open-Meteo (o INMET não tem previsão por coordenada).
 */
@Service
@RequiredArgsConstructor
public class ClimaService {

    public static final long TAMANHO_MAXIMO = 5L * 1024 * 1024;

    public record ResumoImportacao(String estacao, int importados, int substituidos, LocalDate primeiroDia, LocalDate ultimoDia) {}

    /** Previsão de 7 dias para a tela, o Quadro do dia e o e-mail. */
    public record PrevisaoClima(String local, Double latitude, Double longitude, String fonte,
                                OpenMeteoCliente.Atual atual, List<OpenMeteoCliente.DiaPrevisao> dias) {}

    private static final Logger log = LoggerFactory.getLogger(ClimaService.class);
    private static final Duration VALIDADE_PREVISAO = Duration.ofMinutes(30);
    private static final Duration ESPERA_APOS_FALHA = Duration.ofMinutes(10);
    /** Período máximo baixado do Open-Meteo de uma vez (o histórico é guardado no banco). */
    private static final int MAX_DIAS_HISTORICO = 3 * 366;

    private record PrevisaoEmCache(Instant em, OpenMeteoCliente.Previsao previsao) {}

    private final ClimaRepository climaRepository;
    private final FazendaRepository fazendaRepository;
    private final FazendaService fazendaService;
    private final Clock clock;
    private final OpenMeteoFonteClima openMeteo;

    private final Map<String, PrevisaoEmCache> previsoes = new ConcurrentHashMap<>();
    private final Map<String, Instant> falhas = new ConcurrentHashMap<>();

    public List<ClimaDiario> serie(Long fazendaId, LocalDate inicio, LocalDate fim) {
        Fazenda fazenda = fazendaService.verificarPropriedade(fazendaId);
        IndicadoresService.validarPeriodo(inicio, fim);
        return serieDaFazenda(fazenda, inicio, fim);
    }

    /**
     * Clima diário da fazenda (já verificada) no período: da estação do INMET ou do Open-Meteo,
     * baixando e guardando os dias que faltarem. Transação própria: quem chama pode estar numa
     * transação só de leitura (ex.: exportação do CSV) e aqui é preciso gravar.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<ClimaDiario> serieDaFazenda(Fazenda fazenda, LocalDate inicio, LocalDate fim) {
        String chave = chaveClima(fazenda);
        if (chave == null) return List.of();
        if (OpenMeteoFonteClima.ehChave(chave)) completarOpenMeteo(chave, inicio, fim);
        return climaRepository.serie(chave, inicio, fim);
    }

    /** Previsão da fazenda do usuário autenticado. */
    public PrevisaoClima previsao(Long fazendaId) {
        Fazenda fazenda = fazendaService.verificarPropriedade(fazendaId);
        double[] c = coordenadas(fazenda);
        if (c == null) {
            throw new RegraNegocioException("Informe a cidade e a UF ou a latitude/longitude da fazenda nas configurações "
                    + "(engrenagem no topo) para ver o clima.");
        }
        try {
            return montarPrevisao(fazenda, c);
        } catch (FonteClimaException e) {
            log.warn("Clima: previsão indisponível para a fazenda {}: {}", fazendaId, e.getMessage());
            throw new RegraNegocioException("Não foi possível buscar a previsão do tempo agora. Tente de novo mais tarde.");
        }
    }

    /**
     * Previsão sem checagem de usuário — para o Quadro do dia e o e-mail diário. Vazio se a fazenda
     * não tem localização ou se o Open-Meteo falhar (o resto do quadro não pode depender disso).
     */
    public Optional<PrevisaoClima> previsaoDaFazenda(Long fazendaId) {
        try {
            Fazenda fazenda = fazendaRepository.findById(fazendaId).orElse(null);
            if (fazenda == null) return Optional.empty();
            double[] c = coordenadas(fazenda);
            return c == null ? Optional.empty() : Optional.of(montarPrevisao(fazenda, c));
        } catch (FonteClimaException | RuntimeException e) {
            log.warn("Clima: previsão indisponível para a fazenda {}: {}", fazendaId, e.getMessage());
            return Optional.empty();
        }
    }

    private PrevisaoClima montarPrevisao(Fazenda fazenda, double[] c) throws FonteClimaException {
        String chave = OpenMeteoFonteClima.chave(c[0], c[1]);
        Instant agora = Instant.now(clock);
        PrevisaoEmCache cache = previsoes.get(chave);
        OpenMeteoCliente.Previsao p;
        if (cache != null && cache.em().plus(VALIDADE_PREVISAO).isAfter(agora)) {
            p = cache.previsao();
        } else {
            p = openMeteo.previsao(c[0], c[1]);
            previsoes.put(chave, new PrevisaoEmCache(agora, p));
        }
        return new PrevisaoClima(rotuloLocal(fazenda, c), c[0], c[1], "Open-Meteo", p.atual(), p.dias());
    }

    /** "estação" usada em clima_diario: o código do INMET ou a chave de coordenadas do Open-Meteo. */
    String chaveClima(Fazenda fazenda) {
        if (fazenda.getEstacaoInmet() != null) return fazenda.getEstacaoInmet();
        double[] c = coordenadas(fazenda);
        return c == null ? null : OpenMeteoFonteClima.chave(c[0], c[1]);
    }

    /**
     * Latitude/longitude da fazenda. Sem elas, tenta pela cidade/UF (no máximo uma tentativa a cada
     * 10 minutos por fazenda) e grava o resultado, que a pessoa pode corrigir nas configurações.
     */
    double[] coordenadas(Fazenda fazenda) {
        if (fazenda.getLatitude() != null && fazenda.getLongitude() != null) {
            return new double[]{fazenda.getLatitude().doubleValue(), fazenda.getLongitude().doubleValue()};
        }
        if (fazenda.getCidade() == null || fazenda.getCidade().isBlank()) return null;
        String chaveFalha = "geo:" + fazenda.getId();
        if (emEspera(chaveFalha)) return null;
        try {
            Optional<OpenMeteoCliente.Coordenadas> achou = openMeteo.geocodificar(fazenda.getCidade(), fazenda.getEstado());
            if (achou.isEmpty()) {
                falhas.put(chaveFalha, Instant.now(clock));
                return null;
            }
            fazenda.setLatitude(BigDecimal.valueOf(achou.get().latitude()).setScale(6, RoundingMode.HALF_UP));
            fazenda.setLongitude(BigDecimal.valueOf(achou.get().longitude()).setScale(6, RoundingMode.HALF_UP));
            fazendaRepository.save(fazenda);
            log.info("Clima: localização da fazenda {} encontrada pela cidade: {}", fazenda.getId(), achou.get().nome());
            return new double[]{achou.get().latitude(), achou.get().longitude()};
        } catch (FonteClimaException | RuntimeException e) {
            falhas.put(chaveFalha, Instant.now(clock));
            log.warn("Clima: não foi possível localizar a cidade da fazenda {}: {}", fazenda.getId(), e.getMessage());
            return null;
        }
    }

    /**
     * Baixa do Open-Meteo os dias que faltam no banco (até ontem; o dia de hoje ainda está
     * incompleto) e grava. Falhas não interrompem a consulta: devolve o que já houver.
     */
    void completarOpenMeteo(String chave, LocalDate inicio, LocalDate fim) {
        LocalDate ontem = LocalDate.now(clock).minusDays(1);
        LocalDate ate = fim.isAfter(ontem) ? ontem : fim;
        LocalDate de = inicio.isBefore(ate.minusDays(MAX_DIAS_HISTORICO)) ? ate.minusDays(MAX_DIAS_HISTORICO) : inicio;
        if (de.isAfter(ate) || emEspera(chave)) return;

        Set<LocalDate> existentes = climaRepository.datasExistentes(chave, de, ate);
        List<LocalDate> faltando = new ArrayList<>();
        for (LocalDate d = de; !d.isAfter(ate); d = d.plusDays(1)) {
            if (!existentes.contains(d)) faltando.add(d);
        }
        if (faltando.isEmpty()) return;
        try {
            int gravados = 0;
            for (ClimaDiario dia : openMeteo.buscar(chave, faltando.get(0), faltando.get(faltando.size() - 1))) {
                if (faltando.contains(dia.data()) && climaRepository.inserirSeNaoExiste(dia)) gravados++;
            }
            if (gravados > 0) log.info("Clima: {} dia(s) do Open-Meteo gravados para {}", gravados, chave);
        } catch (FonteClimaException | RuntimeException e) {
            falhas.put(chave, Instant.now(clock));
            log.warn("Clima: histórico do Open-Meteo indisponível para {}: {}", chave, e.getMessage());
        }
    }

    private boolean emEspera(String chave) {
        Instant falhou = falhas.get(chave);
        return falhou != null && falhou.plus(ESPERA_APOS_FALHA).isAfter(Instant.now(clock));
    }

    private static String rotuloLocal(Fazenda fazenda, double[] c) {
        if (fazenda.getCidade() != null && !fazenda.getCidade().isBlank()) {
            return fazenda.getCidade().trim() + (fazenda.getEstado() != null && !fazenda.getEstado().isBlank()
                    ? "/" + fazenda.getEstado().trim().toUpperCase(Locale.ROOT) : "");
        }
        return String.format(Locale.ROOT, "%.4f, %.4f", c[0], c[1]);
    }

    @Transactional
    public Fazenda atualizarLocalizacao(Long fazendaId, LocalizacaoRequest dados) {
        Fazenda fazenda = fazendaService.verificarPropriedade(fazendaId);
        fazenda.setLatitude(dados.getLatitude() == null ? null : dados.getLatitude().setScale(6, RoundingMode.HALF_UP));
        fazenda.setLongitude(dados.getLongitude() == null ? null : dados.getLongitude().setScale(6, RoundingMode.HALF_UP));
        String estacao = dados.getEstacaoInmet() == null ? "" : dados.getEstacaoInmet().trim().toUpperCase(Locale.ROOT);
        fazenda.setEstacaoInmet(estacao.isEmpty() ? null : estacao);
        falhas.remove("geo:" + fazendaId); // localização nova: pode tentar de novo pela cidade
        return fazendaRepository.save(fazenda);
    }

    /** Importa um CSV histórico de clima para a estação configurada na fazenda (substitui dias existentes). */
    @Transactional
    public ResumoImportacao importar(Long fazendaId, MultipartFile arquivo) throws IOException {
        Fazenda fazenda = fazendaService.verificarPropriedade(fazendaId);
        String estacao = fazenda.getEstacaoInmet();
        if (estacao == null) {
            throw new RegraNegocioException("Informe a estação do INMET nas configurações antes de importar o clima.");
        }
        if (arquivo == null || arquivo.isEmpty()) throw new RegraNegocioException("Envie um arquivo CSV de clima.");
        if (arquivo.getSize() > TAMANHO_MAXIMO) throw new RegraNegocioException("Arquivo muito grande (máximo 5 MB).");

        CsvFonteClima csv;
        try {
            csv = new CsvFonteClima(ImportacaoProducaoService.decodificar(arquivo.getBytes()), clock.getZone());
        } catch (IllegalArgumentException e) {
            throw new RegraNegocioException(e.getMessage());
        }
        String doArquivo = csv.estacaoDoArquivo();
        if (doArquivo != null && !doArquivo.equals(estacao)) {
            throw new RegraNegocioException("O arquivo é da estação " + doArquivo + ", mas a fazenda usa a estação " + estacao + ".");
        }

        List<ClimaDiario> dias;
        try {
            dias = csv.buscar(estacao, null, LocalDate.now(clock));
        } catch (FonteClimaException e) {
            throw new RegraNegocioException(e.getMessage());
        }
        if (dias.isEmpty()) {
            throw new RegraNegocioException("Nenhum dia completo no arquivo (são necessárias ao menos 18 horas com temperatura e umidade por dia).");
        }
        int substituidos = 0;
        for (ClimaDiario d : dias) {
            if (climaRepository.salvarOuSubstituir(d)) substituidos++;
        }
        return new ResumoImportacao(estacao, dias.size() - substituidos, substituidos,
                dias.get(0).data(), dias.get(dias.size() - 1).data());
    }
}
