-- Plateforme de gestion. Le secret du code temporaire n'est pas enregistré : il est calculé à partir du sel et d'un secret du serveur.
ALTER TABLE administrateur ADD COLUMN sel bytea NOT NULL;
-- Un code temporaire ne sert qu'une fois.
ALTER TABLE administrateur ADD COLUMN dernier_code bigint NOT NULL DEFAULT 0;
ALTER TABLE contestation ADD COLUMN date_reponse timestamptz;
CREATE INDEX journal_date ON journal (date);
