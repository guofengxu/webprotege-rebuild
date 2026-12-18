import { flushPromises, type VueWrapper } from "@vue/test-utils";
import { nextTick } from "vue";
import { afterEach, expect, test } from "vitest";
import { renderWithProviders } from "@/shared/testing/renderWithProviders";
import {
  AMBIGUOUS_A,
  AMBIGUOUS_B,
  syntaxError,
} from "./fixtures";
import manchesterEn from "./locales/en-US";
import manchesterZh from "./locales/zh-CN";
import ManchesterErrorPanel from "./ManchesterErrorPanel.vue";

afterEach(() => {
  localStorage.removeItem("wp.locale");
});

test("renders line, column, token, expected types and keywords, and locate control", async () => {
  const { wrapper } = await mountPanel({
    props: {
      error: syntaxError({
        expectedKeywords: ["SubClassOf:", "EquivalentTo:"],
      }),
      canEdit: true,
    },
  });

  expect(wrapper.text()).toContain("第 3 行第 9 列");
  expect(wrapper.text()).toContain("记号 Gadget");
  expect(wrapper.text()).toContain("期望类型：类");
  expect(wrapper.text()).toContain("期望关键字：EquivalentTo:、SubClassOf:");
  const live = wrapper.get('[data-testid="manchester-error-panel"]');
  expect(live.attributes("aria-live")).toBe("polite");
  expect(live.attributes("role")).toBe("status");
  const locate = wrapper.get('[data-testid="manchester-locate"]');
  expect(locate.text()).toBe("定位");
  await locate.trigger("click");
  expect(wrapper.getComponent(ManchesterErrorPanel).emitted("locate")).toEqual([
    [syntaxError().offset],
  ]);
  wrapper.unmount();
});

test("renders unsupported ontology locator and nesting-too-deep copy", async () => {
  const locator = await mountPanel({
    props: {
      error: syntaxError({
        token: "[",
        expectedEntityTypes: [],
        ontologyLocator: true,
      }),
      canEdit: true,
    },
  });
  expect(locator.wrapper.text()).toContain("不支持 [in …]");
  expect(
    locator.wrapper.find('[data-testid="manchester-create-as-CLASS"]').exists(),
  ).toBe(false);
  locator.wrapper.unmount();

  const nesting = await mountPanel({
    props: {
      error: syntaxError({
        token: "(",
        expectedEntityTypes: [],
        message: "nesting deeper than 100",
      }),
      canEdit: true,
    },
  });
  expect(nesting.wrapper.text()).toContain("嵌套过深");
  nesting.wrapper.unmount();
});

test("renders foreign axiom text without create-as or locate", async () => {
  const { wrapper } = await mountPanel({
    props: {
      foreignAxiom: "Class: Bin SubClassOf: owl:Thing",
      canEdit: true,
    },
  });
  expect(wrapper.text()).toContain("Class: Bin SubClassOf: owl:Thing");
  expect(wrapper.find('[data-testid="manchester-locate"]').exists()).toBe(false);
  expect(wrapper.find('[data-testid="manchester-create-as-CLASS"]').exists()).toBe(
    false,
  );
  wrapper.unmount();
});

test("shows create-as buttons for expected first-period types", async () => {
  const { wrapper } = await mountPanel({
    props: {
      error: syntaxError({
        expectedEntityTypes: ["CLASS", "OBJECT_PROPERTY", "DATATYPE"],
      }),
      canEdit: true,
    },
  });
  expect(wrapper.get('[data-testid="manchester-create-as-CLASS"]').text()).toBe(
    "创建为类",
  );
  expect(
    wrapper.get('[data-testid="manchester-create-as-OBJECT_PROPERTY"]').text(),
  ).toBe("创建为对象属性");
  expect(
    wrapper.find('[data-testid="manchester-create-as-DATATYPE"]').exists(),
  ).toBe(false);

  await wrapper.get('[data-testid="manchester-create-as-CLASS"]').trigger("click");
  expect(wrapper.getComponent(ManchesterErrorPanel).emitted("createAs")).toEqual([
    ["Gadget", "CLASS"],
  ]);
  wrapper.unmount();
});

test("hides create-as when the name is ambiguous", async () => {
  const { wrapper } = await mountPanel({
    props: {
      error: syntaxError({
        ambiguousEntities: [AMBIGUOUS_A, AMBIGUOUS_B],
      }),
      canEdit: true,
    },
  });
  expect(wrapper.text()).toContain("名称有歧义");
  expect(wrapper.find('[data-testid="manchester-create-as-CLASS"]').exists()).toBe(
    false,
  );
  wrapper.unmount();
});

test("hides create-as without edit permission", async () => {
  const { wrapper } = await mountPanel({
    props: {
      error: syntaxError(),
      canEdit: false,
    },
  });
  expect(wrapper.find('[data-testid="manchester-create-as-CLASS"]').exists()).toBe(
    false,
  );
  wrapper.unmount();
});

async function mountPanel(options: {
  props: {
    error?: ReturnType<typeof syntaxError>;
    foreignAxiom?: string;
    canEdit?: boolean;
  };
}) {
  const rendered = await renderWithProviders(ManchesterErrorPanel, {
    props: options.props,
  });
  const i18n = resolveI18n(rendered.wrapper);
  i18n.global.mergeLocaleMessage("zh-CN", manchesterZh);
  i18n.global.mergeLocaleMessage("en-US", manchesterEn);
  i18n.global.locale.value = "en-US";
  await nextTick();
  i18n.global.locale.value = "zh-CN";
  await nextTick();
  await flushPromises();
  return rendered;
}

function resolveI18n(wrapper: VueWrapper): {
  global: {
    mergeLocaleMessage: (locale: string, message: object) => void;
    locale: { value: string };
  };
} {
  const provides = wrapper.vm.$.appContext.provides as Record<
    PropertyKey,
    {
      global: {
        mergeLocaleMessage: (locale: string, message: object) => void;
        locale: { value: string };
      };
    }
  >;
  const key = Reflect.ownKeys(provides).find(
    (entry) => String(entry) === "Symbol(vue-i18n)",
  );
  expect(key).toBeDefined();
  const i18n = provides[key as PropertyKey];
  if (i18n === undefined) {
    throw new Error("vue-i18n provide missing");
  }
  return i18n;
}
