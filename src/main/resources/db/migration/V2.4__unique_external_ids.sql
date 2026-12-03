ALTER TABLE "league_external_ids"
    ADD CONSTRAINT "league_external_ids_provider_external_id_key" UNIQUE ("provider", "external_id");
ALTER TABLE "tournament_external_ids"
    ADD CONSTRAINT "tournament_external_ids_provider_external_id_key" UNIQUE ("provider", "external_id");
ALTER TABLE "club_external_ids"
    ADD CONSTRAINT "club_external_ids_provider_external_id_key" UNIQUE ("provider", "external_id");
