<?php

namespace App\Repositories;

use App\Models\AcademicProduct;
use App\Models\AcademicProductFile;
use App\Models\AcademicProductReviewEvent;
use App\Models\User;
use Illuminate\Contracts\Pagination\LengthAwarePaginator;
use Illuminate\Database\Eloquent\Builder;
use Illuminate\Database\Eloquent\Collection;
use Illuminate\Support\Facades\DB;

class AcademicProductWorkflowRepository
{
    public function reviewQueue(int $perPage): LengthAwarePaginator
    {
        return AcademicProduct::query()
            ->withCount(['files as active_files_count' => fn (Builder $query) => $query->where('is_active', true)])
            ->with(['productType:id,name,group', 'researchLine:id,name', 'subjectArea:id,name', 'authors'])
            ->where('status', 'in_review')
            ->orderBy('submitted_at')
            ->paginate($perPage);
    }

    public function history(AcademicProduct $product): Collection
    {
        return AcademicProductReviewEvent::query()
            ->with('actor:id,name,role')
            ->where('academic_product_id', $product->id)
            ->orderBy('created_at')
            ->orderBy('id')
            ->get();
    }

    public function transition(
        AcademicProduct $product,
        User $actor,
        string $expectedStatus,
        string $newStatus,
        array $attributes = [],
        ?string $note = null,
        bool $requirePrimaryFile = false,
    ): AcademicProduct {
        return DB::transaction(function () use ($product, $actor, $expectedStatus, $newStatus, $attributes, $note, $requirePrimaryFile): AcademicProduct {
            $locked = AcademicProduct::query()->whereKey($product->id)->lockForUpdate()->firstOrFail();
            abort_if($locked->status !== $expectedStatus, 409, 'El estado del producto cambió. Actualizá la pantalla antes de continuar.');
            if ($requirePrimaryFile) {
                $hasPrimary = AcademicProductFile::query()
                    ->where('academic_product_id', $locked->id)
                    ->where('is_active', true)
                    ->where('is_primary', true)
                    ->exists();
                abort_unless($hasPrimary, 422, 'Adjuntá un documento principal antes de aprobar o publicar el producto.');
            }
            $locked->update([...$attributes, 'status' => $newStatus]);
            AcademicProductReviewEvent::query()->create([
                'academic_product_id' => $locked->id,
                'actor_id' => $actor->id,
                'from_status' => $expectedStatus,
                'to_status' => $newStatus,
                'note' => $note,
            ]);

            return $locked->refresh();
        });
    }
}
