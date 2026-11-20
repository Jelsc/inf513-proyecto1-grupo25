<?php

use Illuminate\Database\Migrations\Migration;
use Illuminate\Database\Schema\Blueprint;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Schema;

return new class extends Migration
{
    public function up(): void
    {
        Schema::create('repository_metric_events', function (Blueprint $table) {
            $table->uuid('id')->primary();
            $table->string('event_type', 32)->index();
            $table->string('metric_key', 180)->index();
            $table->string('outcome', 24)->nullable();
            $table->foreignId('user_id')->nullable()->constrained()->nullOnDelete();
            $table->text('source_ip')->nullable();
            $table->timestamps();
        });

        if (DB::getDriverName() === 'pgsql') {
            DB::unprepared(<<<'SQL'
                CREATE OR REPLACE FUNCTION increment_repository_metric_from_event()
                RETURNS trigger AS $$
                BEGIN
                    INSERT INTO repository_metrics (metric_key, count, created_at, updated_at)
                    VALUES (NEW.metric_key, 1, NEW.created_at, NEW.updated_at)
                    ON CONFLICT (metric_key) DO UPDATE
                    SET count = repository_metrics.count + 1,
                        updated_at = EXCLUDED.updated_at;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql;

                CREATE TRIGGER repository_metric_events_increment_counter
                AFTER INSERT ON repository_metric_events
                FOR EACH ROW EXECUTE FUNCTION increment_repository_metric_from_event();
            SQL);
        }
    }

    public function down(): void
    {
        if (DB::getDriverName() === 'pgsql') {
            DB::unprepared('DROP TRIGGER IF EXISTS repository_metric_events_increment_counter ON repository_metric_events');
            DB::unprepared('DROP FUNCTION IF EXISTS increment_repository_metric_from_event()');
        }

        Schema::dropIfExists('repository_metric_events');
    }
};
