<?php

namespace App\Repositories;

use App\Models\AcademicProduct;
use App\Models\Researcher;
use App\Models\ResearchProject;
use App\Models\User;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Support\Facades\DB;

class ResearchProjectRepository
{
    public function paginate(User $user, bool $administrator, int $perPage): LengthAwarePaginator
    {
        return $this->queryWithRelations()
            ->when(! $administrator, fn (Builder $query) => $query->where('owner_id', $user->id))
            ->orderByDesc('updated_at')
            ->orderByDesc('id')
            ->paginate($perPage);
    }

    public function create(array $attributes, User $owner, array $researchers, array $productIds): ResearchProject
    {
        return DB::transaction(function () use ($attributes, $owner, $researchers, $productIds): ResearchProject {
            $project = ResearchProject::query()->create([
                ...$attributes,
                'owner_id' => $owner->id,
                'status' => 'draft',
            ]);
            $this->replaceResearchers($project, $researchers);
            $project->products()->sync($productIds);

            return $this->findWithRelations($project->id);
        });
    }

    public function update(ResearchProject $project, array $attributes, ?array $researchers, ?array $productIds): ResearchProject
    {
        return DB::transaction(function () use ($project, $attributes, $researchers, $productIds): ResearchProject {
            $project->update($attributes);
            if ($researchers !== null) {
                $this->replaceResearchers($project, $researchers);
            }
            if ($productIds !== null) {
                $project->products()->sync($productIds);
            }

            return $this->findWithRelations($project->id);
        });
    }

    public function productsAvailableTo(array $productIds, User $user, bool $administrator): array
    {
        if ($productIds === []) {
            return [];
        }

        return AcademicProduct::query()
            ->whereIn('id', $productIds)
            ->when(! $administrator, fn (Builder $query) => $query->where('owner_id', $user->id))
            ->pluck('id')
            ->map(fn ($id) => (int) $id)
            ->all();
    }

    public function present(ResearchProject $project): array
    {
        return [
            'id' => $project->id,
            'owner_id' => $project->owner_id,
            'research_line' => $project->researchLine,
            'title' => $project->title,
            'researchers' => $project->researchers->map(fn (Researcher $researcher) => [
                'id' => $researcher->id,
                'name' => $researcher->name,
                'career_unit' => $researcher->career_unit,
                'position' => $researcher->pivot->position,
            ])->values(),
            'products' => $project->products->map(fn (AcademicProduct $product) => [
                'id' => $product->id,
                'code' => $product->code,
                'title' => $product->title,
            ])->values(),
            'start_date' => $project->start_date?->toDateString(),
            'end_date' => $project->end_date?->toDateString(),
            'summary' => $project->summary,
            'status' => $project->status,
            'created_at' => $project->created_at,
            'updated_at' => $project->updated_at,
        ];
    }

    private function replaceResearchers(ResearchProject $project, array $researchers): void
    {
        $oldResearcherIds = $project->researchers()->pluck('researchers.id');
        $project->researchers()->detach();

        foreach (array_values($researchers) as $position => $researcherData) {
            $researcher = Researcher::query()->create([
                'name' => trim($researcherData['name']),
                'career_unit' => isset($researcherData['career_unit']) ? trim($researcherData['career_unit']) : null,
            ]);
            $project->researchers()->attach($researcher->id, ['position' => $position + 1]);
        }

        Researcher::query()->whereIn('id', $oldResearcherIds)->whereDoesntHave('projects')->delete();
    }

    private function findWithRelations(int $id): ResearchProject
    {
        return $this->queryWithRelations()->findOrFail($id);
    }

    private function queryWithRelations(): Builder
    {
        return ResearchProject::query()->with([
            'researchLine:id,name,is_active',
            'researchers',
            'products:id,code,title',
        ]);
    }
}
