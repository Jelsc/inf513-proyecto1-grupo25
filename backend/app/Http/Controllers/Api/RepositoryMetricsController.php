<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\RepositoryMetricEvent;
use App\Services\RepositoryMetricsService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class RepositoryMetricsController extends Controller
{
    public function pageVisitCount(Request $request, RepositoryMetricsService $metrics): JsonResponse
    {
        $data = $request->validate(['page' => ['required', 'string', 'max:160']]);

        return response()->json(['count' => $metrics->pageVisitCount($data['page'], $request->user())]);
    }

    public function pageVisit(Request $request, RepositoryMetricsService $metrics): JsonResponse
    {
        $data = $request->validate(['page' => ['required', 'string', 'max:160'], 'event_id' => ['required', 'uuid']]);

        return response()->json(['count' => $metrics->recordPageVisit($data['page'], $request->user(), $data['event_id'])]);
    }

    public function reports(RepositoryMetricsService $metrics): JsonResponse
    {
        return response()->json(['data' => $metrics->reports()]);
    }

    public function loginEvents(): JsonResponse
    {
        $events = RepositoryMetricEvent::query()->where('event_type', 'login')->latest()->paginate(30);

        return response()->json(['data' => $events->through(fn (RepositoryMetricEvent $event) => [
            'id' => $event->id,
            'outcome' => $event->outcome,
            'source_ip' => $event->source_ip,
            'occurred_at' => $event->created_at?->toIso8601String(),
            'user_id' => $event->user_id,
        ])]);
    }
}
