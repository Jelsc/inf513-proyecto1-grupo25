<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\BelongsToMany;
use Illuminate\Database\Eloquent\Relations\HasMany;

#[Fillable(['code', 'owner_id', 'product_type_id', 'research_line_id', 'subject_area_id', 'title', 'career_unit', 'production_year', 'summary', 'keywords', 'status', 'submitted_at', 'approved_at', 'published_at'])]
class AcademicProduct extends Model
{
    protected function casts(): array
    {
        return [
            'production_year' => 'integer',
            'keywords' => 'array',
            'submitted_at' => 'datetime',
            'approved_at' => 'datetime',
            'published_at' => 'datetime',
        ];
    }

    public function owner(): BelongsTo
    {
        return $this->belongsTo(User::class, 'owner_id');
    }

    public function productType(): BelongsTo
    {
        return $this->belongsTo(ProductType::class);
    }

    public function researchLine(): BelongsTo
    {
        return $this->belongsTo(ResearchLine::class);
    }

    public function subjectArea(): BelongsTo
    {
        return $this->belongsTo(SubjectArea::class);
    }

    public function authors(): BelongsToMany
    {
        return $this->belongsToMany(AcademicAuthor::class, 'academic_product_authors')
            ->withPivot('position')
            ->orderBy('academic_product_authors.position');
    }

    public function files(): HasMany
    {
        return $this->hasMany(AcademicProductFile::class)->orderByDesc('version');
    }

    public function reviewEvents(): HasMany
    {
        return $this->hasMany(AcademicProductReviewEvent::class)->orderBy('created_at')->orderBy('id');
    }
}
