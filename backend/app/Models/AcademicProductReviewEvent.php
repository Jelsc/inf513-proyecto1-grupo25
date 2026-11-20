<?php

namespace App\Models;

use Illuminate\Database\Eloquent\Attributes\Fillable;
use Illuminate\Database\Eloquent\Model;
use Illuminate\Database\Eloquent\Relations\BelongsTo;

#[Fillable(['academic_product_id', 'actor_id', 'from_status', 'to_status', 'note'])]
class AcademicProductReviewEvent extends Model
{
    public function product(): BelongsTo
    {
        return $this->belongsTo(AcademicProduct::class, 'academic_product_id');
    }

    public function actor(): BelongsTo
    {
        return $this->belongsTo(User::class, 'actor_id');
    }
}
