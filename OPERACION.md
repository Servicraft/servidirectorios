# Operación de Servidirectorios

## Actualización

1. Detén las instancias que compartan la base de datos y respalda la base y la configuración. Evita mezclar versiones porque el plugin antiguo desconoce las reservas de pago.
2. Verifica los rangos de créditos y los precios de `config.yml`. Los contratos antiguos carecen de datos históricos de pago. La primera migración usa la configuración vigente para completar `slots.credits` y `slots.weekly`. Si falta la tarifa, se inhabilitan los cobros y reembolsos de ese puesto hasta que se configure y reinicie el plugin.
3. Compila con `gradle build` y un JDK compatible con Spigot 1.21.3. Instala únicamente `build/libs/servidirectorios-1.0.0.jar`. El archivo con sufijo `-plain` carece de las dependencias integradas.
4. Inicia una instancia para la migración y comprueba el registro. El usuario de MySQL necesita permisos para crear tablas e índices y añadir columnas. Vault necesita un proveedor de economía. Los pagos en créditos requieren LeaderOS.

Cada contrato conserva la moneda y la tarifa de la compra durante las renovaciones. Los cambios de precio se aplican al contratar un puesto libre. El reembolso prorratea la tarifa por los días restantes, contando el último día parcial y redondeando el importe a dos decimales.

La limpieza se ejecuta al arrancar y cada cinco minutos. Elimina contratos vencidos sin operaciones pendientes y accesos sin contrato. Conserva el historial de clics.

## Operaciones pendientes

Una reserva en `pending_operations` bloquea cambios de titularidad, compras y devoluciones duplicadas del mismo puesto. Las reservas son normales durante un pago. Si el proveedor no confirma el resultado, falla una compensación o el servidor se interrumpe, la reserva puede persistir. El registro identifica el puesto y el token.

Para revisar una incidencia, detén las instancias que usen esa base, conserva un respaldo y consulta las reservas.

```sql
SELECT token, slot_index, shortcut_id, owner, credits, amount, weeks, created_at
FROM pending_operations
ORDER BY created_at;
```

- El índice comienza en cero y la fecha está en milisegundos Unix. `credits` indica si corresponde revisar LeaderOS o Vault.
- Si `weeks` vale cero, se trata de una eliminación con reembolso. Si el proveedor confirma el abono, completa únicamente la eliminación del contrato identificado por el puesto y `shortcut_id`. Si lo rechazó, conserva el contrato.
- Si `weeks` es positivo, se trata de una compra o renovación. Comprueba tanto el cargo como cualquier devolución compensatoria. Si hubo un cargo sin contrato ni devolución, corresponde restituir el saldo una sola vez en la misma moneda.

La reserva por sí sola no acredita un movimiento de saldo. Mantén el bloqueo mientras haya dudas. Una vez conciliados el saldo y el contrato, retira únicamente la reserva identificada por el token y el puesto afectados. Registra la resolución antes de reactivar las instancias.
