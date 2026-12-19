-- Clima pelo Open-Meteo (sem estação do INMET): a "estação" passa a ser uma chave com as
-- coordenadas da fazenda (ex.: "om:-27.10:-52.62"), maior que os 4 caracteres do código do INMET.
ALTER TABLE clima_diario ALTER COLUMN estacao TYPE VARCHAR(40);

ALTER TABLE clima_diario DROP CONSTRAINT IF EXISTS clima_diario_fonte_check;
ALTER TABLE clima_diario ADD CONSTRAINT clima_diario_fonte_check
    CHECK (fonte IN ('inmet', 'csv', 'open-meteo'));
