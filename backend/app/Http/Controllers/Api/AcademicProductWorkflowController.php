<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\AcademicProduct;
use App\Services\AcademicProductEditorialService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class AcademicProductWorkflowController extends Controller
{
    public function history(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        return response()->json(['data' => $editorial->history($request->user(), $product)]);
    }

    public function submit(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        return response()->json(['data' => $editorial->present($editorial->submit($request->user(), $product))]);
    }

    public function revise(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        return response()->json(['data' => $editorial->present($editorial->revise($request->user(), $product))]);
    }

    public function reviewQueue(Request $request, AcademicProductEditorialService $editorial): JsonResponse
    {
        $filters = $request->validate(['per_page' => ['sometimes', 'integer', 'min:1', 'max:50']], [
            'integer' => 'El campo :attribute debe ser un número entero.',
            'min' => 'El campo :attribute debe ser al menos :min.',
            'max' => 'El campo :attribute no puede superar :max.',
        ], ['per_page' => 'resultados por página']);
        $page = $editorial->reviewQueue((int) ($filters['per_page'] ?? 12));

        return response()->json([
            'data' => $page->getCollection()->map(fn (AcademicProduct $product) => $editorial->present($product))->all(),
            'meta' => [
                'current_page' => $page->currentPage(),
                'last_page' => $page->lastPage(),
                'per_page' => $page->perPage(),
                'total' => $page->total(),
            ],
        ]);
    }

    public function observe(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        $data = $request->validate(['note' => ['required', 'string', 'max:3000']], $this->messages(), $this->attributes());

        return response()->json(['data' => $editorial->present($editorial->observe($request->user(), $product, $data['note']))]);
    }

    public function reject(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        $data = $request->validate(['note' => ['required', 'string', 'max:3000']], $this->messages(), $this->attributes());

        return response()->json(['data' => $editorial->present($editorial->reject($request->user(), $product, $data['note']))]);
    }

    public function approve(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        $data = $request->validate(['note' => ['sometimes', 'nullable', 'string', 'max:3000']], $this->messages(), $this->attributes());

        return response()->json(['data' => $editorial->present($editorial->approve($request->user(), $product, $data['note'] ?? null))]);
    }

    public function publish(Request $request, AcademicProduct $product, AcademicProductEditorialService $editorial): JsonResponse
    {
        return response()->json(['data' => $editorial->present($editorial->publish($request->user(), $product))]);
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'string' => 'El campo :attribute debe ser texto.',
            'max' => 'El campo :attribute no puede superar :max caracteres.',
        ];
    }

    private function attributes(): array
    {
        return ['note' => 'nota', 'per_page' => 'resultados por página'];
    }
}
