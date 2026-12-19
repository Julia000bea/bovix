import { useEffect, useMemo, useRef, useState } from "react";
import { Plus, TrendingUp, Trash2, Upload, Loader2, CheckCircle, ChevronDown, ChevronRight, History } from "lucide-react";
import { LineChart, Line, XAxis, YAxis, CartesianGrid, Tooltip, ResponsiveContainer, Legend, ReferenceLine } from "recharts";
import { Field, EmptyState, ErrorText, inputCls, inputStyle } from "../components/ui";
import AnimalPicker from "../components/AnimalPicker";
import { C, ehMacho, fMono } from "../utils/tokens";
import { addDays, formatDate, todayStr } from "../utils/date";
import { novaOrdenha } from "../models/Ordenha";
import { rotuloAnimal } from "../models/Animal";
import { ordenhaService } from "../services/ordenhaService";
import { litrosPorDia } from "../utils/producao";
import { climaService } from "../services/climaService";
import { SeloItu } from "../components/ClimaCard";
import { fmt, tempo } from "../utils/clima";

// O estado "ordenha" (useFarmData) tem só os últimos 60 dias e é sempre o mais atualizado (lançamentos,
// exclusões, fila offline). O histórico busca na API o período escolhido e usa o estado para esses 60 dias.
const DIAS_NO_ESTADO = 60;
const PERIODOS_RAPIDOS = [
  { rotulo: "Este mês", meses: 0 },
  { rotulo: "3 meses", meses: 2 },
  { rotulo: "6 meses", meses: 5 },
  { rotulo: "12 meses", meses: 11 },
];

/** Primeiro dia do mês, N meses antes do mês atual. */
function inicioDoMes(mesesAtras) {
  const hoje = new Date();
  const d = new Date(hoje.getFullYear(), hoje.getMonth() - mesesAtras, 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-01`;
}

function nomeDoMes(chave) {
  const [y, m] = chave.split("-").map(Number);
  const nome = new Date(y, m - 1, 1).toLocaleDateString("pt-BR", { month: "long", year: "numeric" });
  return nome.charAt(0).toUpperCase() + nome.slice(1);
}

const litrosTxt = (n) => Number(n || 0).toLocaleString("pt-BR", { maximumFractionDigits: 1 });
const ORDEM_PERIODO = { "Manhã": 0, "Tarde": 1, "Dia todo": 2 };

export default function Ordenha({ data }) {
  const { animais, ordenha, setOrdenha } = data;
  const [open, setOpen] = useState(false);
  const [form, setForm] = useState(novaOrdenha());
  const [salvando, setSalvando] = useState(false);
  const [erro, setErro] = useState("");

  const [salvoAgora, setSalvoAgora] = useState("");
  const formRef = useRef(null);
  const ativos = animais.filter((a) => a.status === "Ativa" && !ehMacho(a)); // mesma lista do seletor

  /** Coloca o cursor num campo do formulário (data-campo="animal" | "data" | "periodo" | "litros" | "dias"). */
  const focar = (campo) => {
    setTimeout(() => {
      const el = formRef.current?.querySelector(`[data-campo="${campo}"]`);
      el?.focus();
      if (el?.select && el.tagName === "INPUT" && el.type !== "date") el.select();
    }, 0);
  };

  useEffect(() => {
    if (open) focar(form.animalId ? "litros" : "animal");
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  // continuar = true: mantém o formulário aberto (data e período ficam); por animal, já seleciona o próximo
  const add = async (continuar = false) => {
    if (!form.litros) {
      setErro("Informe os litros.");
      focar("litros");
      return;
    }
    setSalvando(true);
    setErro("");
    try {
      const dados = { ...form, diasColeta: form.animalId ? 1 : Number(form.diasColeta) || 1 };
      const criados = await ordenhaService.criar(dados, form.animalId || undefined);
      setOrdenha((prev) => [...prev, ...criados]);
      if (!continuar) {
        setSalvoAgora("");
        setForm(novaOrdenha());
        setOpen(false);
        return;
      }
      const litrosTxt = Number(form.litros).toLocaleString("pt-BR");
      if (form.animalId) {
        const i = ativos.findIndex((a) => String(a.id) === String(form.animalId));
        const atual = ativos[i];
        const proximo = ativos[i + 1];
        setSalvoAgora(`${rotuloAnimal(atual)}: ${litrosTxt} L salvo (${form.periodo}, ${formatDate(form.data)}). `
          + (proximo ? `Próximo: ${rotuloAnimal(proximo)}.` : "Era o último animal da lista."));
        setForm({ ...form, animalId: proximo ? String(proximo.id) : "", litros: "" });
        focar(proximo ? "litros" : "animal");
      } else {
        setSalvoAgora(`Total do rebanho: ${litrosTxt} L salvo (${formatDate(form.data)}).`);
        setForm({ ...form, litros: "", diasColeta: 1 });
        focar("data");
      }
    } catch (e) {
      setSalvoAgora("");
      setErro(e.message || "Não foi possível salvar a ordenha.");
      focar("litros");
    } finally {
      setSalvando(false);
    }
  };

  /** Enter passa para o próximo campo; no último campo, salva e continua. */
  const aoTeclar = (e) => {
    if (e.key !== "Enter" || e.target.tagName === "BUTTON" || e.target.tagName === "TEXTAREA") return;
    e.preventDefault();
    if (salvando) return;
    const ordem = ["animal", "data", "periodo", "litros", ...(form.animalId ? [] : ["dias"])];
    const atual = e.target.getAttribute("data-campo");
    const i = ordem.indexOf(atual);
    if (i === -1 || i === ordem.length - 1) add(true);
    else focar(ordem[i + 1]);
  };

  const [importando, setImportando] = useState(false);
  const [resumo, setResumo] = useState(null);

  // ---------------------------------------------------------------- histórico por período
  const [de, setDe] = useState(inicioDoMes(2));
  const [ate, setAte] = useState(todayStr());
  const [historico, setHistorico] = useState([]); // o que a API devolveu para o período
  const [carregandoHist, setCarregandoHist] = useState(false);
  const [erroHist, setErroHist] = useState("");
  const [mesesAbertos, setMesesAbertos] = useState(null); // null = só o mês mais recente aberto
  const janela = addDays(todayStr(), -DIAS_NO_ESTADO);

  // ---------------------------------------------------------------- clima de cada dia (ITU)
  const [clima, setClima] = useState({}); // data → { tempMax, tempMin, ituMax, ituMedio, ... }

  /** Clima dos dias do período e dos últimos 14 dias (gráfico). Sem clima, a tela segue sem. */
  const carregarClima = async (inicio, fim) => {
    const hoje = todayStr();
    const ate = fim > hoje ? hoje : fim;
    let ini = inicio < addDays(hoje, -13) ? inicio : addDays(hoje, -13);
    if (ini < addDays(ate, -1095)) ini = addDays(ate, -1095); // a API aceita até 3 anos por consulta
    try {
      const lista = await climaService.serie(ini, ate);
      setClima((prev) => {
        const m = { ...prev };
        for (const d of lista || []) m[d.data] = d;
        return m;
      });
    } catch {
      /* sem clima (sem localização ou fora do ar): só não mostra */
    }
    // hoje ainda não está no histórico: usa a previsão do dia
    climaService.previsao().then((p) => {
      const dia = p?.dias?.find((d) => d.data === hoje);
      if (dia) setClima((prev) => ({ ...prev, [hoje]: { ...dia, previsao: true } }));
    }).catch(() => {});
  };

  const buscarHistorico = async (inicio = de, fim = ate) => {
    if (!inicio || !fim) return;
    if (inicio > fim) {
      setErroHist("A data inicial é depois da data final.");
      return;
    }
    setErroHist("");
    // período todo dentro dos últimos 60 dias: o estado já tem tudo, não precisa buscar
    if (inicio >= janela) {
      setHistorico([]);
      return;
    }
    setCarregandoHist(true);
    try {
      setHistorico(await ordenhaService.listarPorPeriodo(inicio, fim < janela ? fim : addDays(janela, -1)));
    } catch (e) {
      setErroHist(e.message || "Não foi possível carregar o histórico.");
    } finally {
      setCarregandoHist(false);
    }
  };

  useEffect(() => {
    buscarHistorico();
    carregarClima(de, ate);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const escolherPeriodo = (meses) => {
    const inicio = inicioDoMes(meses);
    const fim = todayStr();
    setDe(inicio);
    setAte(fim);
    setMesesAbertos(null);
    buscarHistorico(inicio, fim);
    carregarClima(inicio, fim);
  };

  const filtrar = () => {
    setMesesAbertos(null);
    buscarHistorico();
    if (de && ate && de <= ate) carregarClima(de, ate);
  };

  const importar = async (e) => {
    const arquivo = e.target.files?.[0];
    e.target.value = "";
    if (!arquivo) return;
    setImportando(true);
    setErro("");
    setResumo(null);
    try {
      const r = await ordenhaService.importar(arquivo);
      setResumo(r);
      // recarrega só as ordenhas (recarregar tudo trocaria a tela pelo "carregando" e sumiria com o resumo)
      if (r.importadas + r.substituidas > 0) {
        setOrdenha(await ordenhaService.listarPorPeriodo(addDays(todayStr(), -60), todayStr()));
        buscarHistorico(); // o CSV pode ter dias antigos
      }
    } catch (err) {
      setErro(err.message || "Não foi possível importar o arquivo.");
    } finally {
      setImportando(false);
    }
  };

  const remove = async (registro) => {
    const msg = registro.coletaId
      ? `Este registro faz parte de uma coleta de ${registro.diasColeta} dias. Remover a coleta inteira?`
      : "Remover este registro de ordenha?";
    if (!window.confirm(msg)) return;
    setErro("");
    try {
      await ordenhaService.remover(registro.id);
      const fica = (e) => e.id !== registro.id && !(registro.coletaId && e.coletaId === registro.coletaId);
      setOrdenha((prev) => prev.filter(fica));
      setHistorico((prev) => prev.filter(fica));
    } catch (e) {
      setErro(e.message || "Não foi possível remover o registro.");
    }
  };

  const chartData = useMemo(() => {
    const porDia = litrosPorDia(ordenha);
    const dias = [];
    for (let i = 13; i >= 0; i--) dias.push(addDays(todayStr(), -i));
    return dias.map((d) => ({ data: formatDate(d).slice(0, 5), litros: porDia[d] || 0, itu: clima[d]?.ituMax ?? null }));
  }, [ordenha, clima]);
  const temItu = chartData.some((d) => d.itu !== null);

  const meses = useMemo(() => {
    const doPeriodo = [
      ...historico.filter((o) => o.data < janela),
      ...ordenha.filter((o) => o.data >= janela),
    ].filter((o) => o.data >= de && o.data <= ate);

    const porMes = {};
    for (const o of doPeriodo) (porMes[o.data.slice(0, 7)] ||= []).push(o);

    return Object.entries(porMes)
      .sort(([a], [b]) => (a < b ? 1 : -1))
      .map(([chave, lista]) => {
        const porDia = litrosPorDia(lista); // não conta em dobro total do rebanho + por animal
        const total = Object.values(porDia).reduce((s, v) => s + v, 0);
        const dias = Object.keys(porDia).length;
        const registros = [...lista].sort((a, b) =>
          a.data !== b.data ? (a.data < b.data ? 1 : -1) : (ORDEM_PERIODO[a.periodo] ?? 9) - (ORDEM_PERIODO[b.periodo] ?? 9));
        const porDiaLista = [];
        for (const reg of registros) {
          const ultimo = porDiaLista[porDiaLista.length - 1];
          if (ultimo && ultimo.data === reg.data) ultimo.registros.push(reg);
          else porDiaLista.push({ data: reg.data, registros: [reg], litros: porDia[reg.data] || 0 });
        }
        return { chave, registros, total, dias, media: dias ? total / dias : 0, porDia: porDiaLista };
      });
  }, [historico, ordenha, de, ate, janela]);

  const totalPeriodo = meses.reduce((s, m) => s + m.total, 0);
  const diasPeriodo = meses.reduce((s, m) => s + m.dias, 0);
  const abertos = mesesAbertos ?? new Set(meses.length ? [meses[0].chave] : []);
  const alternarMes = (chave) => {
    const novo = new Set(abertos);
    if (novo.has(chave)) novo.delete(chave);
    else novo.add(chave);
    setMesesAbertos(novo);
  };
  const todosAbertos = meses.length > 0 && meses.every((m) => abertos.has(m.chave));

  return (
    <div className="flex flex-col gap-4">
      <ErrorText text={erro} />
      <div className="rounded-xl border bg-white p-4" style={{ borderColor: C.line }}>
        <div className="flex items-center gap-2 mb-2">
          <TrendingUp size={16} color={C.leite} />
          <h3 className="text-sm font-semibold" style={{ color: C.ink }}>Produção do rebanho — últimos 14 dias (litros){temItu ? " e ITU máximo" : ""}</h3>
        </div>
        {ordenha.length === 0 ? (
          <EmptyState text="Registre a ordenha para ver o gráfico de produção." />
        ) : (
          <ResponsiveContainer width="100%" height={240}>
            <LineChart data={chartData}>
              <CartesianGrid stroke={C.line} strokeDasharray="3 3" />
              <XAxis dataKey="data" tick={{ fontSize: 11, fill: C.inkSoft }} />
              <YAxis yAxisId="litros" tick={{ fontSize: 11, fill: C.inkSoft }} />
              {temItu && <YAxis yAxisId="itu" orientation="right" domain={[50, 95]} tick={{ fontSize: 11, fill: C.inkSoft }} width={32} />}
              <Tooltip contentStyle={{ fontSize: 12, borderRadius: 8, borderColor: C.line }}
                formatter={(v, nome) => (nome === "ITU máximo" ? [fmt(v, 1), nome] : [`${fmt(v, 1)} L`, nome])} />
              {temItu && <Legend wrapperStyle={{ fontSize: 12 }} />}
              {temItu && <ReferenceLine yAxisId="itu" y={72} stroke="#B0473C" strokeDasharray="4 4" />}
              <Line yAxisId="litros" type="monotone" dataKey="litros" name="Litros" stroke={C.leite} strokeWidth={2} dot={{ r: 3 }} />
              {temItu && <Line yAxisId="itu" type="monotone" dataKey="itu" name="ITU máximo" stroke={C.brinco} strokeWidth={2} strokeDasharray="5 3" dot={{ r: 2 }} connectNulls />}
            </LineChart>
          </ResponsiveContainer>
        )}
      </div>

      {resumo && (
        <div className="rounded-xl border bg-white p-4 text-sm" style={{ borderColor: C.line }}>
          <p style={{ color: C.ink }}>
            Importação concluída: <strong>{resumo.importadas}</strong> dia(s) novos, <strong>{resumo.substituidas}</strong> substituído(s)
            e <strong>{resumo.rejeitadas.length}</strong> linha(s) rejeitada(s).
          </p>
          {resumo.rejeitadas.length > 0 && (
            <ul className="mt-2 text-xs flex flex-col gap-0.5 max-h-48 overflow-y-auto" style={{ color: C.cio }}>
              {resumo.rejeitadas.map((r) => (
                <li key={r.linha}>Linha {r.linha} <span style={{ ...fMono, color: C.inkSoft }}>({r.conteudo})</span>: {r.motivo}</li>
              ))}
            </ul>
          )}
          <button onClick={() => setResumo(null)} className="mt-2 text-xs underline" style={{ color: C.inkSoft }}>Fechar</button>
        </div>
      )}

      <div className="flex flex-wrap justify-end gap-2">
        <label className="flex items-center gap-1.5 px-3 py-2 rounded-lg text-sm font-semibold cursor-pointer border" style={{ borderColor: C.line, color: C.pasto900, backgroundColor: "#fff" }}
          title="CSV com duas colunas: data;litros (total do rebanho por dia)">
          {importando ? <Loader2 size={16} className="animate-spin" /> : <Upload size={16} />}
          Importar CSV (data;litros)
          <input type="file" accept=".csv,text/csv,text/plain" className="hidden" disabled={importando} onChange={importar} />
        </label>
        <button onClick={() => { setSalvoAgora(""); setOpen((o) => !o); }} className="flex items-center gap-1.5 px-3 py-2 rounded-lg text-sm font-semibold" style={{ backgroundColor: C.brinco, color: "#fff" }}>
          <Plus size={16} /> Registrar ordenha
        </button>
      </div>

      {open && (
        <div ref={formRef} onKeyDown={aoTeclar} className="rounded-xl border bg-white p-4 grid sm:grid-cols-2 gap-3" style={{ borderColor: C.line }}>
          <p className="sm:col-span-2 text-xs" style={{ color: C.inkSoft }}>
            Dica: <strong>Enter</strong> passa para o próximo campo; em Litros, salva e já seleciona o próximo animal.
          </p>
          <Field label="Animal (opcional — deixe vazio para total do rebanho)"><AnimalPicker somenteFemeas data-campo="animal" placeholder="Total do rebanho (sem animal)" animais={animais} value={form.animalId} onChange={(v) => setForm({ ...form, animalId: v })} /></Field>
          <Field label="Data"><input data-campo="data" type="date" max={todayStr()} className={inputCls} style={inputStyle} value={form.data} onChange={(e) => setForm({ ...form, data: e.target.value })} /></Field>
          <Field label="Período">
            <select data-campo="periodo" className={inputCls} style={inputStyle} value={form.periodo} onChange={(e) => setForm({ ...form, periodo: e.target.value })}>
              <option>Manhã</option><option>Tarde</option><option>Dia todo</option>
            </select>
          </Field>
          <Field label="Litros *"><input data-campo="litros" type="number" inputMode="decimal" min="0" step="0.1" className={inputCls} style={inputStyle} value={form.litros} onChange={(e) => setForm({ ...form, litros: e.target.value })} /></Field>
          {!form.animalId && (
            <div className="sm:col-span-2">
              <Field label="Coleta de quantos dias?">
                <input data-campo="dias" type="number" min="1" max="31" className={inputCls} style={inputStyle} value={form.diasColeta} onChange={(e) => setForm({ ...form, diasColeta: e.target.value })} />
              </Field>
              <p className="text-xs mt-1" style={{ color: C.inkSoft }}>
                Deixe 1 se o volume é deste dia. Se o leite foi coletado a cada N dias, informe N: a data acima é o último dia, e o volume é dividido igualmente entre os N dias (marcados como estimados).
              </p>
            </div>
          )}
          {salvoAgora && (
            <p className="sm:col-span-2 text-sm rounded-lg px-3 py-2 flex items-center gap-1.5" style={{ backgroundColor: C.pasto50, color: C.pasto900 }} role="status">
              <CheckCircle size={16} /> {salvoAgora}
            </p>
          )}
          <div className="sm:col-span-2 flex flex-wrap justify-end gap-2">
            <button onClick={() => { setOpen(false); setSalvoAgora(""); }} className="px-3 py-2 text-sm rounded-lg" style={{ color: C.inkSoft }}>Fechar</button>
            <button onClick={() => add(false)} disabled={salvando} className="px-4 py-2 text-sm rounded-lg font-semibold border" style={{ borderColor: C.pasto900, color: C.pasto900, backgroundColor: "#fff" }}>
              Salvar e fechar
            </button>
            <button onClick={() => add(true)} disabled={salvando} className="px-4 py-2 text-sm rounded-lg font-semibold" style={{ backgroundColor: C.pasto900, color: "#fff" }}>
              {salvando ? "Salvando…" : "Salvar e próximo (Enter)"}
            </button>
          </div>
        </div>
      )}

      <div className="rounded-xl border bg-white p-4 flex flex-col gap-3" style={{ borderColor: C.line }}>
        <div className="flex items-center gap-2">
          <History size={16} color={C.leite} />
          <h3 className="text-sm font-semibold" style={{ color: C.ink }}>Histórico de ordenha</h3>
        </div>

        <div className="flex flex-wrap items-end gap-2">
          <Field label="De">
            <input type="date" max={todayStr()} className={inputCls} style={inputStyle} value={de} onChange={(e) => setDe(e.target.value)} />
          </Field>
          <Field label="Até">
            <input type="date" max={todayStr()} className={inputCls} style={inputStyle} value={ate} onChange={(e) => setAte(e.target.value)} />
          </Field>
          <button onClick={filtrar} disabled={carregandoHist} className="px-4 py-2 text-sm rounded-lg font-semibold flex items-center gap-1.5" style={{ backgroundColor: C.pasto900, color: "#fff" }}>
            {carregandoHist && <Loader2 size={14} className="animate-spin" />} Filtrar
          </button>
        </div>
        <div className="flex flex-wrap gap-1.5">
          {PERIODOS_RAPIDOS.map((p) => (
            <button key={p.rotulo} onClick={() => escolherPeriodo(p.meses)} className="px-2.5 py-1 text-xs rounded-full border"
              style={{ borderColor: C.line, color: C.pasto900, backgroundColor: de === inicioDoMes(p.meses) && ate === todayStr() ? C.pasto50 : "#fff" }}>
              {p.rotulo}
            </button>
          ))}
        </div>

        <ErrorText text={erroHist} />

        {meses.length > 0 && (
          <div className="flex flex-wrap items-center justify-between gap-2 text-sm rounded-lg px-3 py-2" style={{ backgroundColor: C.pasto50, color: C.pasto900 }}>
            <span>
              {formatDate(de)} a {formatDate(ate)}: <strong style={fMono}>{litrosTxt(totalPeriodo)} L</strong> em {diasPeriodo} dia(s)
              {diasPeriodo > 0 && <> · média <strong style={fMono}>{litrosTxt(totalPeriodo / diasPeriodo)} L/dia</strong></>}
            </span>
            <button onClick={() => setMesesAbertos(todosAbertos ? new Set() : new Set(meses.map((m) => m.chave)))} className="text-xs underline">
              {todosAbertos ? "Recolher todos" : "Expandir todos"}
            </button>
          </div>
        )}

        {carregandoHist && meses.length === 0 ? (
          <p className="text-sm flex items-center gap-2" style={{ color: C.inkSoft }}><Loader2 size={14} className="animate-spin" /> Carregando histórico…</p>
        ) : meses.length === 0 ? (
          <EmptyState text="Nenhum registro de ordenha neste período." />
        ) : (
          <div className="flex flex-col gap-2">
            {meses.map((m) => {
              const aberto = abertos.has(m.chave);
              return (
                <div key={m.chave} className="rounded-xl border" style={{ borderColor: C.line }}>
                  <button onClick={() => alternarMes(m.chave)} className="w-full flex items-center gap-2 px-3 py-2.5 text-left" aria-expanded={aberto}>
                    {aberto ? <ChevronDown size={16} color={C.inkSoft} /> : <ChevronRight size={16} color={C.inkSoft} />}
                    <span className="text-sm font-semibold flex-1" style={{ color: C.ink }}>{nomeDoMes(m.chave)}</span>
                    <span className="text-xs hidden sm:inline" style={{ color: C.inkSoft }}>
                      {m.dias} dia(s) · {m.registros.length} registro(s) · média {litrosTxt(m.media)} L/dia
                    </span>
                    <span style={{ ...fMono, color: C.leite, fontWeight: 700 }} className="text-sm">{litrosTxt(m.total)} L</span>
                  </button>
                  {aberto && (
                    <div className="flex flex-col gap-2 px-3 pb-3">
                      <p className="text-xs sm:hidden" style={{ color: C.inkSoft }}>
                        {m.dias} dia(s) · {m.registros.length} registro(s) · média {litrosTxt(m.media)} L/dia
                      </p>
                      <ResumoClimaMes dias={m.porDia.map((d) => clima[d.data]).filter(Boolean)} />
                      {m.porDia.map((dia) => {
                        const c = clima[dia.data];
                        const { Icone, texto } = tempo(c?.codigoTempo);
                        return (
                          <div key={dia.data} className="rounded-lg border" style={{ borderColor: C.line }}>
                            <div className="flex flex-wrap items-center gap-2 px-3 py-2" style={{ backgroundColor: C.pasto50 }}>
                              <span className="text-xs rounded-md px-2 py-0.5" style={{ ...fMono, backgroundColor: "#fff", color: C.pasto900 }}>{formatDate(dia.data)}</span>
                              {c && (
                                <span className="flex items-center gap-1.5 text-xs" style={{ color: C.inkSoft }}
                                  title={c.previsao ? `Previsão de hoje${texto ? " · " + texto : ""}` : "Clima do dia (máxima/mínima e ITU máximo)"}>
                                  {c.previsao && <Icone size={13} />}
                                  {c.tempMax !== null && c.tempMax !== undefined && <span style={fMono}>{fmt(c.tempMax)}°/{fmt(c.tempMin)}°</span>}
                                  <SeloItu itu={c.ituMax} compacto />
                                </span>
                              )}
                              <span className="ml-auto text-sm" style={{ ...fMono, color: C.leite, fontWeight: 700 }}>{litrosTxt(dia.litros)} L</span>
                            </div>
                            <div className="flex flex-col">
                              {dia.registros.map((r) => (
                                <div key={r.id} className="px-3 py-2 flex items-center gap-3 border-t" style={{ borderColor: C.line }}>
                                  <p className="text-sm min-w-0 flex-1" style={{ color: C.ink }}>
                                    {r.animalId ? rotuloAnimal(animais.find((a) => a.id === r.animalId)) : "Total do rebanho"} · {r.periodo}
                                    {r.pendente && <span className="ml-2 text-xs px-1.5 py-0.5 rounded" style={{ backgroundColor: C.pasto50, color: C.inkSoft, border: `1px dashed ${C.line}` }}>aguardando envio</span>}
                                    {r.estimado && <span className="ml-2 text-xs px-1.5 py-0.5 rounded" style={{ backgroundColor: C.brinco + "22", color: C.brincoDark }}>estimado · coleta de {r.diasColeta} dias</span>}
                                  </p>
                                  <span style={{ ...fMono, color: C.leite }} className="text-sm">{litrosTxt(r.litros)} L</span>
                                  <button onClick={() => remove(r)} className="p-1 rounded-md hover:bg-gray-100" title="Remover"><Trash2 size={15} color={C.cio} /></button>
                                </div>
                              ))}
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}

/** Clima do mês: média do ITU máximo dos dias com ordenha e quantos passaram de 72. */
function ResumoClimaMes({ dias }) {
  const comItu = dias.filter((d) => d.ituMax !== null && d.ituMax !== undefined);
  if (comItu.length === 0) return null;
  const mediaMax = comItu.reduce((soma, d) => soma + d.ituMax, 0) / comItu.length;
  const estresse = comItu.filter((d) => d.ituMax >= 72).length;
  return (
    <p className="text-xs flex flex-wrap items-center gap-1.5" style={{ color: C.inkSoft }}>
      Clima do mês: ITU máximo médio <SeloItu itu={mediaMax} compacto />
      · {estresse} de {comItu.length} dia(s) com estresse térmico (ITU 72 ou mais)
    </p>
  );
}
