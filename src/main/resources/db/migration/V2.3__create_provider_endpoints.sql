CREATE TABLE "provider_endpoints"
(
    "id"           bigint PRIMARY KEY,
    "provider"     varchar NOT NULL,
    "kind"         varchar NOT NULL,
    "url_template" varchar NOT NULL,
    CONSTRAINT "provider_endpoints_provider_kind_key" UNIQUE ("provider", "kind")
);

-- Seeded once, from Flyway placeholders; later env changes do not update these rows.
INSERT INTO "provider_endpoints" ("id", "provider", "kind", "url_template")
VALUES (1, 'LOLESPORTS', 'TOURNAMENT', '${lolApiUrlTournament}{leagueId}'),
       (2, 'LOLESPORTS', 'MATCH', '${lolApiUrlMatch}{leagueId}'),
       (3, 'LOLESPORTS', 'SETS', '${lolApiUrlSets}{matchId}'),
       (4, 'PANDASCORE', 'BRACKETS', '${pandascoreApiUrlBrackets}{tournamentId}/brackets'),
       (5, 'NAVER', 'SCHEDULE_MONTH',
        'https://esports-api.game.naver.com/service/v2/schedule/month?month={month}&topLeagueId={topLeagueId}&relay=false');
