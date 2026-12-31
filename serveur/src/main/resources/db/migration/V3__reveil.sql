-- Réveil des téléphones endormis par le service de notification.
ALTER TABLE membre ADD COLUMN dernier_reveil timestamptz;

-- Un téléphone qui n'a pas répondu à son dernier réveil est sans Internet : on ne compte plus sur lui jusqu'à son retour.
CREATE FUNCTION reveillable(m membre, instant timestamptz) RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT m.jeton_reveil IS NOT NULL AND coalesce(m.derniere_vue > instant - interval '3 days', false)
        AND (m.dernier_reveil IS NULL OR m.dernier_reveil <= m.derniere_vue OR m.dernier_reveil > instant - interval '30 seconds')
$$;
