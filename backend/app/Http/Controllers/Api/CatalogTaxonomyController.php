<?php

namespace App\Http\Controllers\Api;

use App\Http\Controllers\Controller;
use App\Services\CatalogTaxonomyService;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Validation\Rule;

class CatalogTaxonomyController extends Controller
{
    private const GROUPS = ['research', 'extension', 'academic'];

    public function index(CatalogTaxonomyService $taxonomies): JsonResponse
    {
        return response()->json(['data' => $taxonomies->listForSelection()]);
    }

    public function administrationIndex(string $taxonomy, CatalogTaxonomyService $taxonomies): JsonResponse
    {
        return response()->json(['data' => $taxonomies->listForAdministration($taxonomy)]);
    }

    public function store(Request $request, string $taxonomy, CatalogTaxonomyService $taxonomies): JsonResponse
    {
        $data = $request->validate($this->rules($taxonomy), $this->messages(), $this->attributes());
        $item = $taxonomies->create($taxonomy, $data);

        return response()->json(['data' => $item], 201);
    }

    public function update(Request $request, string $taxonomy, int $taxonomyId, CatalogTaxonomyService $taxonomies): JsonResponse
    {
        $data = $request->validate($this->rules($taxonomy, true, $taxonomyId), $this->messages(), $this->attributes());
        $item = $taxonomies->update($taxonomy, $taxonomyId, $data);

        return response()->json(['data' => $item]);
    }

    private function rules(string $taxonomy, bool $partial = false, ?int $ignoreId = null): array
    {
        $table = match ($taxonomy) {
            'product-types' => 'product_types',
            'research-lines' => 'research_lines',
            'subject-areas' => 'subject_areas',
            default => abort(404, 'La clasificación solicitada no existe.'),
        };
        $required = $partial ? ['sometimes', 'required'] : ['required'];
        $nameUnique = Rule::unique($table, 'name')->ignore($ignoreId);
        $rules = [
            'name' => [...$required, 'string', 'max:160', $nameUnique],
            'is_active' => ['sometimes', 'boolean'],
        ];

        if ($taxonomy === 'product-types') {
            $rules['group'] = [...$required, 'string', Rule::in(self::GROUPS)];
        }

        return $rules;
    }

    private function messages(): array
    {
        return [
            'required' => 'El campo :attribute es obligatorio.',
            'string' => 'El campo :attribute debe ser texto.',
            'max' => 'El campo :attribute no puede superar :max caracteres.',
            'unique' => 'Ya existe una clasificación con ese nombre.',
            'boolean' => 'El estado seleccionado no es válido.',
            'in' => 'Seleccioná un grupo válido.',
        ];
    }

    private function attributes(): array
    {
        return ['name' => 'nombre', 'group' => 'grupo', 'is_active' => 'estado'];
    }
}
