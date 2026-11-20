<?php

namespace App\Repositories;

use App\Models\RepositoryMetric;
use App\Models\RepositoryMetricEvent;
use Illuminate\Support\Facades\Crypt;
use Illuminate\Support\Facades\DB;

class RepositoryMetricsRepository
{
    public function increment(string $key): int
    {
        DB::table('repository_metrics')->upsert(
            [['metric_key' => $key, 'count' => 1, 'created_at' => now(), 'updated_at' => now()]],
            ['metric_key'],
            ['count' => DB::raw('repository_metrics.count + 1'), 'updated_at'],
        );

        return (int) RepositoryMetric::query()->whereKey($key)->value('count');
    }

    public function recordEvent(array $event): bool
    {
        if (($event['source_ip'] ?? null) !== null) {
            $event['source_ip'] = Crypt::encryptString($event['source_ip']);
        }

        $inserted = RepositoryMetricEvent::query()->insertOrIgnore([
            ...$event,
            'created_at' => now(),
            'updated_at' => now(),
        ]) === 1;

        if ($inserted && DB::getDriverName() === 'sqlite') {
            $this->increment($event['metric_key']);
        }

        return $inserted;
    }

    public function count(string $key): int
    {
        return (int) (RepositoryMetric::query()->whereKey($key)->value('count') ?? 0);
    }

    public function counts(string $prefix): array
    {
        return RepositoryMetric::query()->where('metric_key', 'like', $prefix.'%')
            ->pluck('count', 'metric_key')->map(fn ($count) => (int) $count)->all();
    }
}
