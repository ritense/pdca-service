import { describe, expect, it } from 'vitest';
import { heeftStartActie, ProductType, startSoort } from './types';

const producttype = (acties: ProductType['acties']): ProductType => ({
  uuid: 'p1', code: 'FINANCIELE-INTAKE', naam: 'Financiele Intake', themas: [], organisaties: [], keywords: [], parameters: [], acties,
});
const startActie = (soort?: unknown) => ({
  uuid: 'a1', naam: 'startinstrument', mapping: soort === undefined ? null : { static: [{ name: 'soort', value: soort }] },
});

describe('startSoort', () => {
  it('reads the soort of the StartInstrument actie, case-insensitively', () => {
    expect(startSoort(producttype([startActie(' Formulier ')]))).toBe('formulier');
    expect(startSoort(producttype([startActie('verzoek')]))).toBe('verzoek');
  });

  it('is a verzoek without soort, without mapping or without StartInstrument actie', () => {
    expect(startSoort(producttype([startActie()]))).toBe('verzoek');
    expect(startSoort(producttype([startActie(3)]))).toBe('verzoek');
    expect(startSoort(producttype([{ uuid: 'a2', naam: 'Anders', mapping: { static: [{ name: 'soort', value: 'formulier' }] } }])))
      .toBe('verzoek');
    expect(heeftStartActie(producttype(undefined))).toBe(false);
  });
});
