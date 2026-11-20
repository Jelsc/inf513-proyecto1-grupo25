<?php

namespace App\Services;

use App\Models\ProductType;
use App\Models\ResearchLine;
use App\Models\SubjectArea;
use App\Repositories\CatalogTaxonomyRepository;
use Illuminate\Database\Eloquent\Collection;

class CatalogTaxonomyService
{
    public function __construct(private readonly CatalogTaxonomyRepository $taxonomies) {}

    public function listForSelection(): array
    {
        return [
            'product_types' => $this->taxonomies->list('product-types', true),
            'research_lines' => $this->taxonomies->list('research-lines', true),
            'subject_areas' => $this->taxonomies->list('subject-areas', true),
        ];
    }

    public function listForAdministration(string $taxonomy): Collection
    {
        return $this->taxonomies->list($taxonomy, true);
    }

    public function create(string $taxonomy, array $attributes): ProductType|ResearchLine|SubjectArea
    {
        return $this->taxonomies->create($taxonomy, $attributes);
    }

    public function update(string $taxonomy, int $id, array $attributes): ProductType|ResearchLine|SubjectArea
    {
        return $this->taxonomies->update($taxonomy, $id, $attributes);
    }
}
