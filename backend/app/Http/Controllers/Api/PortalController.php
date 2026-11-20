<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Services\AcademicProductFileService;
use App\Services\AcademicProductService;
use App\Services\NewsService;
use App\Services\PortalService;
use App\Services\RepositoryMetricsService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Str;

class PortalController extends Controller
{
    public function home(Request $request, PortalService $portal): JsonResponse
    {
        $filters = $request->validate([
            'search' => ['sometimes', 'nullable', 'string', 'max:120'],
        ], [
            'search.string' => 'La búsqueda debe ser texto.',
            'search.max' => 'La búsqueda no puede superar :max caracteres.',
        ]);

        return response()->json(['data' => $portal->home($filters['search'] ?? null)]);
    }

    public function searchProducts(Request $request, AcademicProductService $products): JsonResponse
    {
        $filters = $request->validate([
            'search' => ['sometimes', 'nullable', 'string', 'max:120'],
            'year' => ['sometimes', 'nullable', 'integer', 'min:1900', 'max:2100'],
            'product_type_id' => ['sometimes', 'nullable', 'integer', 'min:1'],
            'research_line_id' => ['sometimes', 'nullable', 'integer', 'min:1'],
            'subject_area_id' => ['sometimes', 'nullable', 'integer', 'min:1'],
            'page' => ['sometimes', 'integer', 'min:1', 'max:1000000'],
            'per_page' => ['sometimes', 'integer', 'min:1', 'max:50'],
        ]);

        return response()->json($products->searchPublished($filters));
    }

    public function productFilterOptions(AcademicProductService $products): JsonResponse
    {
        return response()->json(['data' => $products->publicFilterOptions()]);
    }

    public function showNews(string $slug, NewsService $news): JsonResponse
    {
        $item = $news->publishedBySlug($slug);

        abort_if($item === null, 404, 'La noticia solicitada no está disponible.');

        return response()->json(['data' => $item]);
    }

    public function showProduct(Request $request, string $code, AcademicProductService $products, RepositoryMetricsService $metrics): JsonResponse
    {
        $data = $products->publicByCode($code);
        $metrics->recordProductView($code, $this->eventId($request));

        return response()->json(['data' => $data]);
    }

    public function downloadProductFile(Request $request, string $code, AcademicProductFileService $files, RepositoryMetricsService $metrics)
    {
        $response = $files->publicDownload($code);
        $metrics->recordProductDownload($code, $this->eventId($request));

        return $response;
    }

    private function eventId(Request $request): string
    {
        $eventId = $request->header('X-Event-ID') ?? $request->query('event_id');
        abort_if($eventId !== null && (! is_string($eventId) || ! Str::isUuid($eventId)), 422, 'El identificador del evento no es válido.');

        return $eventId ?? (string) Str::uuid();
    }
}
