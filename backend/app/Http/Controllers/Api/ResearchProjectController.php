<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Models\ResearchProject;
use App\Services\ResearchProjectService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;

class ResearchProjectController extends Controller
{
    public function index(Request $request, ResearchProjectService $projects): JsonResponse
    {
        $filters = $request->validate(['per_page' => ['sometimes', 'integer', 'min:1', 'max:50']], $this->messages(), $this->attributes());
        $page = $projects->paginate($request->user(), (int) ($filters['per_page'] ?? 12));

        return response()->json([
            'data' => $page->getCollection()->map(fn (ResearchProject $project) => $projects->present($project))->all(),
            'meta' => [
                'current_page' => $page->currentPage(),
                'last_page' => $page->lastPage(),
                'per_page' => $page->perPage(),
                'total' => $page->total(),
            ],
        ]);
    }

    public function store(Request $request, ResearchProjectService $projects): JsonResponse
    {
        $data = $request->validate($this->rules(), $this->messages(), $this->attributes());
        $project = $projects->create($request->user(), $data);

        return response()->json(['data' => $projects->present($project)], 201);
    }

    public function update(Request $request, ResearchProject $project, ResearchProjectService $projects): JsonResponse
    {
        $data = $request->validate($this->rules(true), $this->messages(), $this->attributes());
        $updated = $projects->update($request->user(), $project, $data);

        return response()->json(['data' => $projects->present($updated)]);
    }

    private function rules(bool $partial = false): array
    {
        $required = $partial ? ['sometimes', 'required'] : ['required'];

        return [
            'research_line_id' => [...$required, 'integer', 'exists:research_lines,id'],
            'title' => [...$required, 'string', 'max:255'],
            'researchers' => [...$required, 'array', 'min:1', 'max:30'],
            'researchers.*.name' => ['required', 'string', 'max:200', 'distinct:ignore_case'],
            'researchers.*.career_unit' => ['sometimes', 'nullable', 'string', 'max:200'],
            'product_ids' => ['sometimes', 'array', 'max:50'],
            'product_ids.*' => ['integer', 'distinct', 'exists:academic_products,id'],
            'start_date' => ['sometimes', 'nullable', 'date'],
            'end_date' => ['sometimes', 'nullable', 'date', 'after_or_equal:start_date'],
            'summary' => [...$required, 'string', 'max:5000'],
        ];
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'integer' => 'Seleccioná una opción válida para :attribute.',
            'exists' => 'La clasificación seleccionada para :attribute no existe.',
            'string' => 'El campo :attribute debe ser texto.',
            'array' => 'El campo :attribute debe contener una lista válida.',
            'min' => 'El campo :attribute debe incluir al menos :min elemento(s).',
            'max' => 'El campo :attribute no puede superar :max.',
            'date' => 'Ingresá una fecha válida para :attribute.',
            'after_or_equal' => 'La fecha de finalización debe ser igual o posterior a la fecha de inicio.',
            'distinct' => 'El campo :attribute no puede repetir valores.',
        ];
    }

    private function attributes(): array
    {
        return [
            'per_page' => 'resultados por página',
            'research_line_id' => 'línea de investigación',
            'title' => 'título',
            'researchers' => 'investigadores',
            'researchers.*.name' => 'nombre de investigador',
            'researchers.*.career_unit' => 'carrera o unidad',
            'product_ids' => 'productos asociados',
            'start_date' => 'fecha de inicio',
            'end_date' => 'fecha de finalización',
            'summary' => 'descripción',
        ];
    }
}
