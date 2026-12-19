import { api, FAZENDA_ID } from "./api";

const base = () => `/fazendas/${FAZENDA_ID()}`;

export const climaService = {
  /** Clima agora e previsão de 7 dias (temperatura, chuva e ITU), pelo Open-Meteo. */
  previsao: () => api.get(`${base()}/clima/previsao`),
  /** Clima diário guardado (até ontem): estação do INMET ou Open-Meteo pela localização da fazenda. */
  serie: (inicio, fim, opcoes) => api.get(`${base()}/clima?inicio=${inicio}&fim=${fim}`, opcoes),
};
