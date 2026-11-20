<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\AcademicProduct;
use App\Services\AcademicProductService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class AcademicProductController extends Controller
{
    public function index(Request $request, AcademicProductService $products): JsonResponse
    {
        $filters = $request->validate([
            'search' => ['sometimes', 'nullable', 'string', 'max:150'],
            'product_type_id' => ['sometimes', 'nullable', 'integer', 'exists:product_types,id'],
            'page' => ['sometimes', 'integer', 'min:1'],
            'per_page' => ['sometimes', 'integer', 'min:1', 'max:50'],
        ], $this->messages(), $this->attributes());
        $page = $products->paginate($request->user(), $filters);

        return response()->json([
            'data' => $page->getCollection()->map(fn (AcademicProduct $product) => $products->present($product))->all(),
            'meta' => [
                'current_page' => $page->currentPage(),
                'last_page' => $page->lastPage(),
                'per_page' => $page->perPage(),
                'total' => $page->total(),
            ],
        ]);
    }

    public function store(Request $request, AcademicProductService $products): JsonResponse
    {
        $data = $request->validate($this->rules(), $this->messages(), $this->attributes());
        $product = $products->create($request->user(), $data);

        return response()->json(['data' => $products->present($product)], 201);
    }

    public function update(Request $request, AcademicProduct $product, AcademicProductService $products): JsonResponse
    {
        $data = $request->validate($this->rules(true), $this->messages(), $this->attributes());
        $updated = $products->update($request->user(), $product, $data);

        return response()->json(['data' => $products->present($updated)]);
    }

    private function rules(bool $partial = false): array
    {
        $required = $partial ? ['sometimes', 'required'] : ['required'];

        return [
            'product_type_id' => [...$required, 'integer', 'exists:product_types,id'],
            'research_line_id' => [...$required, 'integer', 'exists:research_lines,id'],
            'subject_area_id' => [...$required, 'integer', 'exists:subject_areas,id'],
            'title' => [...$required, 'string', 'max:255'],
            'authors' => [...$required, 'array', 'min:1', 'max:20'],
            'authors.*' => ['required', 'string', 'max:200', 'distinct:ignore_case'],
            'career_unit' => [...$required, 'string', 'max:200'],
            'production_year' => [...$required, 'integer', 'min:1900', 'max:'.now()->year],
            'summary' => [...$required, 'string', 'max:5000'],
            'keywords' => [...$required, 'array', 'min:1', 'max:30'],
            'keywords.*' => ['required', 'string', 'max:80', 'distinct:ignore_case'],
        ];
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'array' => 'El campo :attribute debe contener una lista válida.',
            'min' => 'El campo :attribute debe incluir al menos :min elemento(s).',
            'max' => 'El campo :attribute no puede superar :max.',
            'integer' => 'Seleccioná un valor válido para :attribute.',
            'exists' => 'La clasificación seleccionada para :attribute no existe.',
            'string' => 'El campo :attribute debe ser texto.',
            'distinct' => 'El campo :attribute no puede repetir valores.',
        ];
    }

    private function attributes(): array
    {
        return [
            'product_type_id' => 'tipo de producto',
            'research_line_id' => 'línea de investigación',
            'subject_area_id' => 'área temática',
            'title' => 'título',
            'authors' => 'autores',
            'authors.*' => 'autor',
            'career_unit' => 'carrera o unidad',
            'production_year' => 'año de producción',
            'summary' => 'resumen',
            'keywords' => 'palabras clave',
            'keywords.*' => 'palabra clave',
            'search' => 'búsqueda',
            'per_page' => 'resultados por página',
        ];
    }
}
