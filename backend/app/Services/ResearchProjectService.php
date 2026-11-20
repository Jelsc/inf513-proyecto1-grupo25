<?php

namespace App\Services;

use App\Models\ResearchProject;
use App\Models\User;
use App\Repositories\AcademicProductRepository;
use App\Repositories\ResearchProjectRepository;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Validation\ValidationException;

class ResearchProjectService
{
    public function __construct(
        private readonly ResearchProjectRepository $projects,
        private readonly AcademicProductRepository $products,
    ) {}

    public function paginate(User $user, int $perPage): LengthAwarePaginator
    {
        return $this->projects->paginate($user, $user->isAdministrator(), min(max($perPage, 1), 50));
    }

    public function create(User $owner, array $attributes): ResearchProject
    {
        $researchers = $attributes['researchers'];
        $productIds = array_map('intval', $attributes['product_ids'] ?? []);
        unset($attributes['researchers'], $attributes['product_ids']);
        $this->assertValidPeriod($attributes);
        $this->assertActiveResearchLine((int) $attributes['research_line_id']);
        $this->assertProductOwnership($productIds, $owner);

        return $this->projects->create($attributes, $owner, $researchers, $productIds);
    }

    public function update(User $user, ResearchProject $project, array $attributes): ResearchProject
    {
        abort_unless($user->isAdministrator() || $project->owner_id === $user->id, 403, 'Solo quien registró este proyecto o una persona administradora puede modificarlo.');

        $researchers = $attributes['researchers'] ?? null;
        $productIds = array_key_exists('product_ids', $attributes) ? array_map('intval', $attributes['product_ids'] ?? []) : null;
        unset($attributes['researchers'], $attributes['product_ids'], $attributes['owner_id'], $attributes['status']);
        $this->assertValidPeriod(array_merge([
            'start_date' => $attributes['start_date'] ?? $project->start_date?->toDateString(),
            'end_date' => $attributes['end_date'] ?? $project->end_date?->toDateString(),
        ], $attributes));

        if (isset($attributes['research_line_id']) && (int) $attributes['research_line_id'] !== (int) $project->research_line_id) {
            $this->assertActiveResearchLine((int) $attributes['research_line_id']);
        }

        if ($productIds !== null) {
            $this->assertProductOwnership($productIds, $user);
        }

        return $this->projects->update($project, $attributes, $researchers, $productIds);
    }

    public function present(ResearchProject $project): array
    {
        return $this->projects->present($project);
    }

    private function assertActiveResearchLine(int $researchLineId): void
    {
        abort_unless($this->products->taxonomyIsActive('research-lines', $researchLineId), 422, 'Seleccioná una línea de investigación activa.');
    }

    private function assertProductOwnership(array $productIds, User $user): void
    {
        $availableIds = $this->projects->productsAvailableTo($productIds, $user, $user->isAdministrator());
        if (count(array_unique($productIds)) !== count($productIds) || count($availableIds) !== count($productIds)) {
            throw ValidationException::withMessages([
                'product_ids' => ['Seleccioná productos propios y no repetidos.'],
            ]);
        }
    }

    private function assertValidPeriod(array $attributes): void
    {
        if (! empty($attributes['start_date']) && ! empty($attributes['end_date']) && $attributes['end_date'] < $attributes['start_date']) {
            throw ValidationException::withMessages([
                'end_date' => ['La fecha de finalización debe ser igual o posterior a la fecha de inicio.'],
            ]);
        }
    }
}
