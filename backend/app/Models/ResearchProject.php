<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;
use Illuminate\Database\Eloquent\Relations\BelongsToMany;

#[Fillable(['owner_id', 'research_line_id', 'title', 'start_date', 'end_date', 'summary', 'status'])]
class ResearchProject extends Model
{
    protected function casts(): array
    {
        return ['start_date' => 'date:Y-m-d', 'end_date' => 'date:Y-m-d'];
    }

    public function owner(): BelongsTo
    {
        return $this->belongsTo(User::class, 'owner_id');
    }

    public function researchLine(): BelongsTo
    {
        return $this->belongsTo(ResearchLine::class);
    }

    public function researchers(): BelongsToMany
    {
        return $this->belongsToMany(Researcher::class, 'research_project_researchers')
            ->withPivot('position')
            ->orderBy('research_project_researchers.position');
    }

    public function products(): BelongsToMany
    {
        return $this->belongsToMany(AcademicProduct::class, 'research_project_products');
    }
}
