package com.bovix.calculo;

/**
 * Índice de Temperatura e Umidade (ITU / THI):
 * ITU = (1,8·T + 32) − (0,55 − 0,0055·UR)·(1,8·T − 26)
 * T em °C e UR em % (0 a 100). Acima de 72, vacas leiteiras começam a sofrer estresse térmico.
 */
public final class Itu {

    public static final double LIMIAR_ESTRESSE = 72.0;

    private Itu() {}

    public static double calcular(double temperaturaC, double umidadeRelativa) {
        return (1.8 * temperaturaC + 32) - (0.55 - 0.0055 * umidadeRelativa) * (1.8 * temperaturaC - 26);
    }

    /**
     * Faixa de estresse térmico para vacas leiteiras (classificação usual de Armstrong, 1994):
     * até 71 conforto; 72 a 78 leve; 79 a 88 moderado; 89 ou mais severo.
     */
    public static String nivel(double itu) {
        if (itu < LIMIAR_ESTRESSE) return "conforto";
        if (itu < 79) return "leve";
        if (itu < 89) return "moderado";
        return "severo";
    }
}
