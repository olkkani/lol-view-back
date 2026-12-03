ALTER TABLE "leagues" ADD COLUMN "league_kind" varchar NOT NULL DEFAULT 'REGULAR';
ALTER TABLE "clubs" ADD COLUMN "club_kind" varchar NOT NULL DEFAULT 'STANDING';
