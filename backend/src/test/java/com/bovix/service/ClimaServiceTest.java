package com.bovix.service;

import com.bovix.clima.ClimaDiario;
import com.bovix.clima.OpenMeteoCliente;
import com.bovix.clima.OpenMeteoFonteClima;
import com.bovix.dto.LocalizacaoRequest;
import com.bovix.model.Fazenda;
import com.bovix.repository.ClimaRepository;
import com.bovix.repository.FazendaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ClimaServiceTest {

    private static final LocalDate HOJE = LocalDate.of(2026, 10, 28);

    private final ClimaRepository climaRepository = mock(ClimaRepository.class);
    private final FazendaRepository fazendaRepository = mock(FazendaRepository.class);
    private final FazendaService fazendaService = mock(FazendaService.class);
    private final OpenMeteoFonteClima openMeteo = mock(OpenMeteoFonteClima.class);
    private final ClimaService service = new ClimaService(climaRepository, fazendaRepository, fazendaService,
            Clock.fixed(Instant.parse("2026-10-28T12:00:00Z"), ZoneId.of("America/Sao_Paulo")), openMeteo);

    private Fazenda fazenda(String estacao) {
        Fazenda f = Fazenda.builder().id(1L).estacaoInmet(estacao).build();
        when(fazendaService.verificarPropriedade(1L)).thenReturn(f);
        return f;
    }

    @Test
    void serieUsaAEstacaoDaFazenda() {
        fazenda("A001");
        List<ClimaDiario> dados = List.of(new ClimaDiario("A001", HOJE, 25.0, null, null, 70.0, 74.0, null, null, "csv"));
        when(climaRepository.serie("A001", HOJE.minusDays(7), HOJE)).thenReturn(dados);

        assertThat(service.serie(1L, HOJE.minusDays(7), HOJE)).isEqualTo(dados);
    }

    @Test
    void naoAcessaClimaNemLocalizacaoDeOutraFazenda() {
        when(fazendaService.verificarPropriedade(2L)).thenThrow(new AccessDeniedException("não é sua"));

        assertThatThrownBy(() -> service.serie(2L, HOJE, HOJE)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.atualizarLocalizacao(2L, new LocalizacaoRequest())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.importar(2L, new MockMultipartFile("arquivo", new byte[]{1})))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(climaRepository, fazendaRepository);
    }

    @Test
    void localizacaoNormalizaAEstacao() {
        Fazenda f = fazenda(null);
        when(fazendaRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        LocalizacaoRequest req = new LocalizacaoRequest();
        req.setLatitude(new BigDecimal("-15.7894444"));
        req.setLongitude(new BigDecimal("-47.9258333"));
        req.setEstacaoInmet(" a001 ");

        service.atualizarLocalizacao(1L, req);

        assertThat(f.getEstacaoInmet()).isEqualTo("A001");
        assertThat(f.getLatitude()).isEqualByComparingTo("-15.789444");
    }

    @Test
    void importacaoRecusaArquivoDeOutraEstacao() {
        fazenda("A001");
        var arquivo = new MockMultipartFile("arquivo", "inmet.csv", "text/csv",
                "CODIGO (WMO):;B999\nData;Hora UTC;x\n".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.importar(1L, arquivo))
                .isInstanceOf(RegraNegocioException.class)
                .hasMessageContaining("B999");
    }

    @Test
    void importacaoExigeEstacaoConfigurada() {
        fazenda(null);
        assertThatThrownBy(() -> service.importar(1L, new MockMultipartFile("arquivo", new byte[]{1})))
                .isInstanceOf(RegraNegocioException.class);
    }

    @Test
    void importaCsvDiario() throws Exception {
        fazenda("A001");
        when(climaRepository.salvarOuSubstituir(any())).thenReturn(false, true);
        var arquivo = new MockMultipartFile("arquivo", "clima.csv", "text/csv", """
                data;temp_media;temp_max;temp_min;umidade_media
                2026-10-01;25;30;20;70
                2026-10-02;26;31;21;65
                """.getBytes(StandardCharsets.UTF_8));

        var resumo = service.importar(1L, arquivo);

        assertThat(resumo.importados()).isEqualTo(1);
        assertThat(resumo.substituidos()).isEqualTo(1);
        assertThat(resumo.primeiroDia()).isEqualTo(LocalDate.of(2026, 10, 1));
    }

    // ------------------------------------------------------------------ Open-Meteo

    private Fazenda fazendaSemEstacao(String lat, String lon, String cidade, String uf) {
        Fazenda f = Fazenda.builder().id(1L).cidade(cidade).estado(uf)
                .latitude(lat == null ? null : new BigDecimal(lat))
                .longitude(lon == null ? null : new BigDecimal(lon)).build();
        when(fazendaService.verificarPropriedade(1L)).thenReturn(f);
        return f;
    }

    private static ClimaDiario dia(String chave, LocalDate data) {
        return new ClimaDiario(chave, data, 24.0, 30.0, 18.0, 70.0, 72.0, 78.0, 4, "open-meteo");
    }

    @Test
    void semEstacaoUsaOpenMeteoPelasCoordenadasEGuardaOsDiasQueFaltam() throws Exception {
        fazendaSemEstacao("-27.100000", "-52.620000", "Chapecó", "SC");
        String chave = "om:-27.10:-52.62";
        LocalDate inicio = HOJE.minusDays(3);
        when(climaRepository.datasExistentes(chave, inicio, HOJE.minusDays(1))).thenReturn(Set.of(inicio));
        when(openMeteo.buscar(chave, inicio.plusDays(1), HOJE.minusDays(1)))
                .thenReturn(List.of(dia(chave, inicio.plusDays(1)), dia(chave, inicio.plusDays(2))));
        when(climaRepository.inserirSeNaoExiste(any())).thenReturn(true);
        List<ClimaDiario> doBanco = List.of(dia(chave, inicio));
        when(climaRepository.serie(chave, inicio, HOJE)).thenReturn(doBanco);

        assertThat(service.serie(1L, inicio, HOJE)).isEqualTo(doBanco);
        verify(climaRepository, times(2)).inserirSeNaoExiste(any());
    }

    @Test
    void diasJaGuardadosNaoSaoBuscadosDeNovo() throws Exception {
        fazendaSemEstacao("-27.1", "-52.62", null, null);
        String chave = "om:-27.10:-52.62";
        LocalDate inicio = HOJE.minusDays(2);
        when(climaRepository.datasExistentes(chave, inicio, HOJE.minusDays(1)))
                .thenReturn(Set.of(inicio, inicio.plusDays(1)));

        service.serie(1L, inicio, HOJE);

        verify(openMeteo, never()).buscar(any(), any(), any());
    }

    @Test
    void semCoordenadasLocalizaPelaCidadeEGrava() throws Exception {
        Fazenda f = fazendaSemEstacao(null, null, "Chapecó", "SC");
        when(openMeteo.geocodificar("Chapecó", "SC"))
                .thenReturn(Optional.of(new OpenMeteoCliente.Coordenadas(-27.10085, -52.61523, "Chapecó (Santa Catarina)")));
        when(fazendaRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.serie(1L, HOJE.minusDays(1), HOJE);

        assertThat(f.getLatitude()).isEqualByComparingTo("-27.100850");
        assertThat(f.getLongitude()).isEqualByComparingTo("-52.615230");
        verify(climaRepository).serie("om:-27.10:-52.62", HOJE.minusDays(1), HOJE);
    }

    @Test
    void estacaoDoInmetTemPrioridadeSobreOOpenMeteo() throws Exception {
        Fazenda f = fazenda("A001");
        f.setLatitude(new BigDecimal("-27.1"));
        f.setLongitude(new BigDecimal("-52.6"));

        service.serie(1L, HOJE.minusDays(7), HOJE);

        verify(climaRepository).serie("A001", HOJE.minusDays(7), HOJE);
        verifyNoInteractions(openMeteo);
    }

    @Test
    void previsaoSemLocalizacaoPedeParaConfigurar() {
        fazendaSemEstacao(null, null, null, null);

        assertThatThrownBy(() -> service.previsao(1L))
                .isInstanceOf(RegraNegocioException.class)
                .hasMessageContaining("configurações");
    }

    @Test
    void previsaoFicaEmCacheEUsaOsDadosDaFazenda() throws Exception {
        fazendaSemEstacao("-27.1", "-52.62", "Chapecó", "sc");
        var p = new OpenMeteoCliente.Previsao(null, List.of());
        when(openMeteo.previsao(-27.1, -52.62)).thenReturn(p);

        var r1 = service.previsao(1L);
        service.previsao(1L);

        assertThat(r1.local()).isEqualTo("Chapecó/SC");
        assertThat(r1.fonte()).isEqualTo("Open-Meteo");
        verify(openMeteo, times(1)).previsao(-27.1, -52.62);
    }

    @Test
    void previsaoParaOQuadroNaoLancaErro() throws Exception {
        Fazenda f = Fazenda.builder().id(1L).latitude(new BigDecimal("-27.1")).longitude(new BigDecimal("-52.62")).build();
        when(fazendaRepository.findById(1L)).thenReturn(Optional.of(f));
        when(openMeteo.previsao(-27.1, -52.62)).thenThrow(new com.bovix.clima.FonteClimaException("fora do ar"));

        assertThat(service.previsaoDaFazenda(1L)).isEmpty();
    }
}
