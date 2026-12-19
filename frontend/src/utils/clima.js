// Faixas do ITU (Índice de Temperatura e Umidade) para vacas leiteiras — as mesmas do backend
// (Itu.nivel): até 71 conforto; 72 a 78 leve; 79 a 88 moderado; 89 ou mais severo.
import { Sun, CloudSun, Cloud, CloudFog, CloudDrizzle, CloudRain, CloudSnow, CloudLightning } from "lucide-react";

export const NIVEIS_ITU = {
  conforto: { rotulo: "conforto", cor: "#3F7A4F", fundo: "#E3F0E3" },
  leve: { rotulo: "estresse leve", cor: "#9A5D12", fundo: "#FBEBD3" },
  moderado: { rotulo: "estresse moderado", cor: "#B0473C", fundo: "#F8DED9" },
  severo: { rotulo: "estresse severo", cor: "#FFFFFF", fundo: "#7A1F17" },
};

export function nivelItu(itu) {
  if (itu === null || itu === undefined) return null;
  if (itu < 72) return "conforto";
  if (itu < 79) return "leve";
  if (itu < 89) return "moderado";
  return "severo";
}

export const fmt = (n, casas = 0) =>
  n === null || n === undefined ? "—" : Number(n).toLocaleString("pt-BR", { maximumFractionDigits: casas, minimumFractionDigits: 0 });

/** Códigos de tempo da OMM (WMO) usados pelo Open-Meteo → texto e ícone. */
export function tempo(codigo) {
  if (codigo === null || codigo === undefined) return { texto: "", Icone: Cloud };
  if (codigo === 0) return { texto: "Céu limpo", Icone: Sun };
  if (codigo <= 2) return { texto: "Poucas nuvens", Icone: CloudSun };
  if (codigo === 3) return { texto: "Nublado", Icone: Cloud };
  if (codigo === 45 || codigo === 48) return { texto: "Neblina", Icone: CloudFog };
  if (codigo >= 51 && codigo <= 57) return { texto: "Garoa", Icone: CloudDrizzle };
  if ((codigo >= 61 && codigo <= 67) || (codigo >= 80 && codigo <= 82)) return { texto: "Chuva", Icone: CloudRain };
  if ((codigo >= 71 && codigo <= 77) || codigo === 85 || codigo === 86) return { texto: "Neve/granizo", Icone: CloudSnow };
  if (codigo >= 95) return { texto: "Tempestade", Icone: CloudLightning };
  return { texto: "", Icone: Cloud };
}

const DIAS_SEMANA = ["dom", "seg", "ter", "qua", "qui", "sex", "sáb"];
export function diaDaSemana(dataStr) {
  const [y, m, d] = dataStr.split("-").map(Number);
  return DIAS_SEMANA[new Date(y, m - 1, d).getDay()];
}
