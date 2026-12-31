-- Dossier de conception 2.0.0, modèle logique de données.

CREATE TABLE membre (
    id_membre        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Vide quand ce numéro a été repris par un autre téléphone : la ligne ne garde alors que les sanctions.
    cle_publique     bytea UNIQUE CHECK (octet_length(cle_publique) = 32),
    -- Vide pour une personne connue par la seule attestation d'un proche.
    empreinte_numero bytea UNIQUE,
    jeton_reveil     text,
    derniere_vue     timestamptz
);

CREATE TABLE lien (
    id_membre        bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    id_proche        bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    date_declaration timestamptz NOT NULL,
    -- L'attestation reçue par SMS, ou vide si le membre a déclaré ce proche lui-même.
    preuve           bytea,
    retire           boolean NOT NULL DEFAULT false,
    PRIMARY KEY (id_membre, id_proche),
    CHECK (id_membre <> id_proche)
);
CREATE INDEX lien_proche ON lien (id_proche);

-- Un lien compte seulement s'il existe dans les deux sens.
CREATE FUNCTION proches(a bigint, b bigint) RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT count(*) = 2 FROM lien
    WHERE NOT retire AND (id_membre = a AND id_proche = b OR id_membre = b AND id_proche = a)
$$;

CREATE TABLE carte_sim (
    id_sim          uuid PRIMARY KEY,
    id_membre       bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    -- Code du pays et de l'opérateur, par exemple 62401.
    reseau          varchar(6) NOT NULL,
    aide            varchar(10) NOT NULL DEFAULT 'NON' CHECK (aide IN ('NON', 'FAMILLE', 'TOUS')),
    -- Opérateurs que la carte peut joindre, ou vide pour tous.
    portee          varchar(6)[],
    limite_jour     int NOT NULL CHECK (limite_jour BETWEEN 0 AND 70),
    -- Compteurs annoncés par le téléphone, valables pour sa journée en cours.
    relayes_jour    int NOT NULL DEFAULT 0,
    personnels_jour int NOT NULL DEFAULT 0,
    debut_jour      timestamptz NOT NULL
);
CREATE INDEX carte_membre ON carte_sim (id_membre);

CREATE TABLE message_relaye (
    id_message      bytea PRIMARY KEY CHECK (octet_length(id_message) = 16),
    id_expediteur   bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    id_destinataire bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    etat            varchar(10) NOT NULL CHECK (etat IN ('DEPOSE', 'ATTENTE', 'CONFIE', 'ENVOYE', 'RECU', 'EXPIRE', 'ANNULE')),
    k               int NOT NULL CHECK (k BETWEEN 1 AND 64),
    a_envoyer       int NOT NULL,
    -- Faux : Internet seulement, l'expéditeur enverra lui-même le SMS en cas d'échec.
    relais          boolean NOT NULL,
    engagement      bytea NOT NULL,
    date_depot      timestamptz NOT NULL,
    date_etat       timestamptz NOT NULL
);
CREATE INDEX message_expediteur ON message_relaye (id_expediteur, date_etat);
CREATE INDEX message_destinataire ON message_relaye (id_destinataire, date_depot);
CREATE INDEX message_en_cours ON message_relaye (etat) WHERE etat IN ('DEPOSE', 'ATTENTE', 'CONFIE', 'ENVOYE');

CREATE TABLE fragment (
    id_message bytea NOT NULL REFERENCES message_relaye ON DELETE CASCADE,
    rang       int NOT NULL,
    donnees    bytea NOT NULL,
    PRIMARY KEY (id_message, rang)
);

CREATE TABLE enveloppe (
    id_message     bytea NOT NULL REFERENCES message_relaye ON DELETE CASCADE,
    id_sim         uuid NOT NULL REFERENCES carte_sim ON DELETE CASCADE,
    numero_chiffre bytea NOT NULL,
    PRIMARY KEY (id_message, id_sim)
);

CREATE TABLE attribution (
    id_attribution bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_message     bytea NOT NULL REFERENCES message_relaye ON DELETE CASCADE,
    rang           int NOT NULL,
    id_sim         uuid NOT NULL REFERENCES carte_sim ON DELETE CASCADE,
    -- 0 proche commun, 1 proche de l'expéditeur, 2 inconnu.
    distance       int NOT NULL,
    etat           varchar(10) NOT NULL DEFAULT 'CONFIEE' CHECK (etat IN ('CONFIEE', 'ENVOYEE', 'REFUSEE', 'EXPIREE', 'ANNULEE')),
    date_confiee   timestamptz NOT NULL,
    date_limite    timestamptz NOT NULL
);
CREATE INDEX attribution_message ON attribution (id_message);
CREATE INDEX attribution_sim ON attribution (id_sim, date_confiee);
CREATE INDEX attribution_limite ON attribution (date_limite) WHERE etat = 'CONFIEE';

CREATE TABLE administrateur (
    id_administrateur bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nom               text NOT NULL UNIQUE,
    mot_de_passe      text NOT NULL
);

CREATE TABLE sanction (
    id_sanction       bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_membre         bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    -- Vide pour une suspension automatique.
    id_administrateur bigint REFERENCES administrateur,
    type              varchar(15) NOT NULL CHECK (type IN ('AVERTISSEMENT', 'PROVISOIRE', 'SUSPENSION', 'BLOCAGE')),
    raison            text NOT NULL,
    date_debut        timestamptz NOT NULL,
    date_fin          timestamptz,
    -- Aucun blocage n'est décidé par une machine.
    CHECK (type = 'PROVISOIRE' OR id_administrateur IS NOT NULL),
    CHECK (type NOT IN ('PROVISOIRE', 'SUSPENSION') OR date_fin IS NOT NULL)
);
CREATE INDEX sanction_membre ON sanction (id_membre);

CREATE FUNCTION sanctionne(membre bigint, instant timestamptz) RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM sanction
        WHERE id_membre = membre AND type <> 'AVERTISSEMENT' AND date_debut <= instant AND (date_fin IS NULL OR date_fin > instant))
$$;

CREATE TABLE signalement (
    id_signalement bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Vide une fois le message oublié, après 30 jours.
    id_message     bytea REFERENCES message_relaye ON DELETE SET NULL,
    id_auteur      bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    id_vise        bigint NOT NULL REFERENCES membre ON DELETE CASCADE,
    id_sanction    bigint REFERENCES sanction ON DELETE SET NULL,
    motif          varchar(12) NOT NULL CHECK (motif IN ('INDESIRABLE', 'MENACE', 'ESCROQUERIE', 'AUTRE')),
    copie          bytea,
    preuve         varchar(12) NOT NULL CHECK (preuve IN ('VERIFIEE', 'NON_VERIFIEE', 'ABSENTE')),
    date           timestamptz NOT NULL,
    date_decision  timestamptz
);
CREATE INDEX signalement_vise ON signalement (id_vise, date);

CREATE TABLE contestation (
    id_contestation bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_sanction     bigint NOT NULL UNIQUE REFERENCES sanction ON DELETE CASCADE,
    texte           text NOT NULL,
    reponse         text,
    date            timestamptz NOT NULL
);

CREATE TABLE journal (
    id_ligne          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_administrateur bigint REFERENCES administrateur,
    action            text NOT NULL,
    raison            text NOT NULL,
    date              timestamptz NOT NULL
);

CREATE TABLE reglage (
    nom    text PRIMARY KEY,
    valeur text NOT NULL
);
