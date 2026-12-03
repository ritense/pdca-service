import { describe, expect, it } from 'vitest';
import { heeftStartActie, ProductType, startSoort } from './types';

const producttype = (acties: ProductType['acties']): ProductType => ({
  uuid: 'p1', code: 'FINANCIELE-INTAKE', naam: 'Financiele Intake',
  themas: [], organisaties: [], facetwaarden: [], keywords: [], parameters: [], acties,
});
const startActie = (type?: string) => ({ uuid: 'a1', naam: 'startinstrument', type });

describe('startSoort', () => {
  it('reads the type of the StartInstrument actie, case-insensitively', () => {
    expect(startSoort(producttype([startActie(' Formulier ')]))).toBe('formulier');
    expect(startSoort(producttype([startActie('api')]))).toBe('verzoek');
  });

  it('is a verzoek unless the StartInstrument actie is a formulier', () => {
    expect(startSoort(producttype([startActie()]))).toBe('verzoek');
    expect(startSoort(producttype([{ uuid: 'a2', naam: 'Anders', type: 'formulier' }]))).toBe('verzoek');
  });
});

describe('heeftStartActie', () => {
  it('needs a StartInstrument actie of type api or formulier', () => {
    expect(heeftStartActie(producttype([startActie('api')]))).toBe(true);
    expect(heeftStartActie(producttype([startActie('Formulier')]))).toBe(true);
    expect(heeftStartActie(producttype([startActie('dmn')]))).toBe(false);
    expect(heeftStartActie(producttype([startActie()]))).toBe(false);
    expect(heeftStartActie(producttype([{ uuid: 'a2', naam: 'Anders', type: 'api' }]))).toBe(false);
    expect(heeftStartActie(producttype(undefined))).toBe(false);
  });
});
