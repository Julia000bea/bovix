import { useEffect, useState } from "react";
import { Thermometer, Droplets, MapPin, Loader2, RotateCcw } from "lucide-react";
import { climaService } from "../services/climaService";
import { C, fDisplay, fMono } from "../utils/tokens";
import { todayStr, formatDate } from "../utils/date";
import { NIVEIS_ITU, nivelItu, fmt, tempo, diaDaSemana } from "../utils/clima";

/** Selo colorido com o ITU e a faixa de estresse. */
export function SeloItu({ itu, compacto = false }) {
  const nivel = nivelItu(itu);
  if (!nivel) return null;
  const cfg = NIVEIS_ITU[nivel];
  return (
    <span className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-xs font-semibold whitespace-nowrap"
      style={{ backgroundColor: cfg.fundo, color: cfg.cor, ...fMono }} title={`ITU ${fmt(itu, 1)} · ${cfg.rotulo}`}>
      ITU {fmt(itu)}{!compacto && <span className="font-normal" style={{ fontFamily: "inherit" }}>· {cfg.rotulo}</span>}
    </span>
  );
}

/**
 * Clima da fazenda no Painel do dia: agora e os próximos 7 dias, com o ITU máximo de cada dia
 * (estresse térmico das vacas). Dados do Open-Meteo pela localização da fazenda.
 */
export default function ClimaCard() {
  const [dados, setDados] = useState(null);
  const [erro, setErro] = useState("");
  const [carregando, setCarregando] = useState(true);
  const [tentativa, setTentativa] = useState(0);

  useEffect(() => {
    let ativo = true;
    setCarregando(true);
    climaService
      .previsao()
      .then((p) => {
        if (!ativo) return;
        setDados(p);
        setErro("");
      })
      .catch((e) => ativo && setErro(e.message || "Não foi possível carregar o clima."))
      .finally(() => ativo && setCarregando(false));
    return () => {
      ativo = false;
    };
  }, [tentativa]);

  const hoje = todayStr();
  const dias = (dados?.dias || []).filter((d) => d.data >= hoje);
  const diaHoje = dias.find((d) => d.data === hoje);
  const atual = dados?.atual;

  return (
    <div className="rounded-2xl border bg-white p-4 sm:p-5" style={{ borderColor: C.line }}>
      <div className="flex items-center justify-between gap-2 mb-3">
        <div className="flex items-center gap-2 min-w-0">
          <Thermometer size={18} color={C.brincoDark} />
          <h2 style={{ ...fDisplay, color: C.ink, fontWeight: 700 }} className="text-lg">Clima da fazenda</h2>
          {dados?.local && (
            <span className="text-xs flex items-center gap-0.5 truncate" style={{ color: C.inkSoft }}>
              <MapPin size={12} /> {dados.local}
            </span>
          )}
        </div>
        {carregando && <Loader2 size={16} className="animate-spin shrink-0" color={C.inkSoft} />}
      </div>

      {erro && !dados ? (
        <div className="text-sm" style={{ color: C.inkSoft }}>
          <p>{erro}</p>
          <button onClick={() => setTentativa((t) => t + 1)} className="mt-2 flex items-center gap-1 text-xs underline">
            <RotateCcw size={12} /> Tentar de novo
          </button>
        </div>
      ) : !dados ? (
        <p className="text-sm" style={{ color: C.inkSoft }}>Carregando a previsão…</p>
      ) : (
        <>
          {/* agora + resumo de hoje */}
          <div className="flex flex-wrap items-end gap-x-5 gap-y-2 mb-4">
            {atual?.temperatura !== null && atual?.temperatura !== undefined && (
              <div>
                <p className="text-xs" style={{ color: C.inkSoft }}>Agora</p>
                <p style={{ ...fMono, color: C.ink }} className="text-3xl font-semibold leading-none">{fmt(atual.temperatura)}°C</p>
              </div>
            )}
            <div className="flex flex-col gap-1 text-xs" style={{ color: C.inkSoft }}>
              {atual?.umidade !== null && atual?.umidade !== undefined && (
                <span className="flex items-center gap-1"><Droplets size={12} /> Umidade {fmt(atual.umidade)}%</span>
              )}
              {atual?.itu !== null && atual?.itu !== undefined && <SeloItu itu={atual.itu} />}
            </div>
            {diaHoje && (
              <div className="text-xs" style={{ color: C.inkSoft }}>
                <p>Hoje: {fmt(diaHoje.tempMin)}° a {fmt(diaHoje.tempMax)}° · chuva {fmt(diaHoje.chuvaMm, 1)} mm
                  {diaHoje.chuvaProbabilidade !== null && ` (${diaHoje.chuvaProbabilidade}%)`}</p>
                {diaHoje.ituMax !== null && (
                  <p className="mt-1 flex flex-wrap items-center gap-1">
                    Pico de hoje: <SeloItu itu={diaHoje.ituMax} />
                    {diaHoje.horaItuMax !== null && <span>por volta das {diaHoje.horaItuMax}h</span>}
                    {diaHoje.horasItuAcima72 > 0 && <span>· {diaHoje.horasItuAcima72} h acima de 72</span>}
                  </p>
                )}
              </div>
            )}
          </div>

          {/* próximos dias */}
          <div className="grid grid-cols-4 sm:grid-cols-7 gap-1.5">
            {dias.slice(0, 7).map((d) => {
              const { texto, Icone } = tempo(d.codigoTempo);
              const nivel = nivelItu(d.ituMax);
              const cfg = nivel ? NIVEIS_ITU[nivel] : null;
              return (
                <div key={d.data} className="rounded-lg p-2 flex flex-col items-center gap-1 text-center"
                  style={{ backgroundColor: C.pasto50, border: `1px solid ${d.data === hoje ? C.pasto700 : "transparent"}` }}
                  title={`${formatDate(d.data)} · ${texto}`}>
                  <span className="text-[11px] font-semibold uppercase" style={{ color: C.inkSoft }}>
                    {d.data === hoje ? "hoje" : diaDaSemana(d.data)}
                  </span>
                  <Icone size={20} color={C.leite} />
                  <span style={{ ...fMono, color: C.ink }} className="text-xs">
                    {fmt(d.tempMax)}°<span style={{ color: C.inkSoft }}>/{fmt(d.tempMin)}°</span>
                  </span>
                  {d.chuvaProbabilidade !== null && d.chuvaProbabilidade >= 20 && (
                    <span className="text-[10px] flex items-center gap-0.5" style={{ color: C.leite }}>
                      <Droplets size={10} /> {d.chuvaProbabilidade}%
                    </span>
                  )}
                  {cfg && (
                    <span className="text-[10px] font-semibold rounded px-1 w-full" style={{ backgroundColor: cfg.fundo, color: cfg.cor, ...fMono }}>
                      ITU {fmt(d.ituMax)}
                    </span>
                  )}
                </div>
              );
            })}
          </div>

          <p className="text-[11px] mt-3" style={{ color: C.inkSoft }}>
            ITU máximo do dia: até 71 conforto · 72–78 estresse leve · 79–88 moderado · 89+ severo.{" "}
            Previsão: <a href="https://open-meteo.com/" target="_blank" rel="noreferrer" className="underline">Open-Meteo.com</a> (CC BY 4.0).
          </p>
        </>
      )}
    </div>
  );
}
