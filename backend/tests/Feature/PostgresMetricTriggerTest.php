<?php

namespace Tests\Feature;

use App\Repositories\RepositoryMetricsRepository;
use Illuminate\Foundation\Testing\RefreshDatabase;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Str;
use Tests\TestCase;

class PostgresMetricTriggerTest extends TestCase
{
    use RefreshDatabase;

    public function test_postgres_trigger_updates_metric_once_for_a_unique_event(): void
    {
        if (DB::getDriverName() !== 'pgsql') {
            $this->markTestSkipped('This integration assertion requires PostgreSQL.');
        }

        $triggerExists = DB::selectOne("SELECT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname = 'repository_metric_events_increment_counter' AND NOT tgisinternal) AS trigger_present")->trigger_present;
        $this->assertTrue((bool) $triggerExists);

        $eventId = (string) Str::uuid();
        $event = ['id' => $eventId, 'event_type' => 'page_view', 'metric_key' => 'page:trigger-test'];
        $repository = app(RepositoryMetricsRepository::class);

        $this->assertTrue($repository->recordEvent($event));
        $this->assertFalse($repository->recordEvent($event));
        $this->assertSame(1, $repository->count('page:trigger-test'));
    }
}
