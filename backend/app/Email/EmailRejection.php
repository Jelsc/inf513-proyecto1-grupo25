<?php

namespace App\Email;

use RuntimeException;

class EmailRejection extends RuntimeException
{
    public function __construct(public readonly string $reason)
    {
        parent::__construct('No se pudo aceptar el mensaje. Revise el formato y la política de origen.');
    }
}
