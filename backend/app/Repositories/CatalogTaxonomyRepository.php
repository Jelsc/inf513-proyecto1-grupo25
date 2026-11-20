<?php

namespace App\Repositories;

use App\Models\ProductType;
use App\Models\ResearchLine;
use App\Models\SubjectArea;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Collection;

class CatalogTaxonomyRepository
{
    private const MODELS = [
        'product-types' => ProductType::class,
        'research-lines' => ResearchLine::class,
        'subject-areas' => SubjectArea::class,
    ];

    public static function modelFor(string $taxonomy): string
    {
        abort_unless(isset(self::MODELS[$taxonomy]), 404, 'La clasificación solicitada no existe.');

        return self::MODELS[$taxonomy];
    }

    public function list(string $taxonomy, bool $includeInactive): Collection
    {
        $model = self::modelFor($taxonomy);

        return $model::query()
            ->when(! $includeInactive, fn (Builder $query) => $query->where('is_active', true))
            ->orderBy('name')
            ->get();
    }

    public function create(string $taxonomy, array $attributes): ProductType|ResearchLine|SubjectArea
    {
        $model = self::modelFor($taxonomy);

        return $model::query()->create($attributes)->refresh();
    }

    public function update(string $taxonomy, int $id, array $attributes): ProductType|ResearchLine|SubjectArea
    {
        $model = self::modelFor($taxonomy);
        $item = $model::query()->findOrFail($id);
        $item->update($attributes);

        return $item->refresh();
    }
}
