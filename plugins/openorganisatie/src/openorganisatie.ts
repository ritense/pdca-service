/*
 * Copyright 2015-2026 Ritense BV, the Netherlands.
 *
 * Licensed under EUPL, Version 1.2 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://joinup.ec.europa.eu/collection/eupl/eupl-text-eupl-12
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import type {RegisterSpec} from "../../register-core/src/contract";

/**
 * The `nl.ritense.openorganisatie@1` contract on the Open Organisatie Organisatie API v0:
 * read-only, and only what the PDCA app shows about a betrokkene: the medewerkers (each with its
 * functies embedded) and the organisatorische eenheden their functies belong to.
 */
export const OPENORGANISATIE: RegisterSpec = {
  contract: "nl.ritense.openorganisatie@1",
  registerName: "Open Organisatie",
  apiPath: "/organisatie/api/v0",
  urlProperty: "openOrganisatieUrl",
  tokenProperty: "openOrganisatieToken",
  unreachableCode: "OPENORGANISATIE_UNREACHABLE",
  resources: {
    medewerkers: {operations: ["list", "get"], queryKeys: ["page", "pageSize"]},
    "organisatorische-eenheid": {operations: ["list"], queryKeys: ["page", "pageSize"]},
  },
};
